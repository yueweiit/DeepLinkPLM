package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.invalid;

/** Imports verified source snapshots without replacing previously imported evidence. */
@Service
public class MoldApplicationBackupImport {
    private final MoldApplicationRepository repo;
    private final MoldApplicationMedia media;
    private final ObjectMapper json;
    private final PlatformTransactionManager transactions;

    public MoldApplicationBackupImport(MoldApplicationRepository repo, MoldApplicationMedia media,
                                       ObjectMapper json, PlatformTransactionManager transactions) {
        this.repo = repo;
        this.media = media;
        this.json = json;
        this.transactions = transactions;
    }

    public void run(Path root, String process) throws Exception {
        Path backup = root.toAbsolutePath().normalize();
        Set<String> verifiedFiles = verifyManifest(backup);
        requireManifestFile(verifiedFiles, "schema.json");
        requireManifestFile(verifiedFiles, "instances.ndjson");
        String digest = manifestDigest(backup);

        if (isCompleted(digest)) return;
        repo.jdbc().update("insert into plm_mold_import_job(manifest_sha256,source_directory) values(?,?) on conflict do nothing",
            digest, backup.toString());

        JsonNode schema = json.readTree(backup.resolve("schema.json").toFile());
        repo.saveSchema(process, schema);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        long sourceRows = importDatabaseSnapshots(backup, digest, verifiedFiles, tx);
        int productCodes = importProductCodeHistory(digest);

        int phoneAliases = importPhoneAliases(digest);
        int phoneCodes = importPhoneCodeItems();
        int phoneBrands = importPhoneBrands(digest);
        int phoneMembers = importPhoneMembers(digest);
        int moldDirectoryRows = importMoldDirectoryRows(digest);
        Map<String, Long> conflicts = recordConflicts(digest);

        int formalInstances = importApprovalInstances(backup, process, schema, tx);
        repo.jdbc().update("""
            update plm_mold_application_activity a set actor_name=d.display_name
              from plm_mold_dingtalk_directory d
             where a.actor_id=d.user_id and a.actor_name is null
            """);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("formalInstances", formalInstances);
        report.put("source", process);
        report.put("sha256Verified", true);
        report.put("sourceSnapshotRows", sourceRows);
        report.put("productCodeHistoryRowsAdded", productCodes);
        report.put("phoneAliases", phoneAliases);
        report.put("phoneCodesAdded", phoneCodes);
        report.put("phoneBrandsAdded", phoneBrands);
        report.put("phoneModelsAdded", phoneMembers);
        report.put("moldDirectoryRowsAdded", moldDirectoryRows);
        report.put("conflicts", conflicts);
        report.put("moldPrefixesPreserved", countHistoricalPrefixes(digest));
        repo.jdbc().update("update plm_mold_import_job set completed_at=now(),report=?::jsonb where manifest_sha256=?",
            repo.json(report), digest);
    }

    private Set<String> verifyManifest(Path root) throws Exception {
        Path manifestFile = root.resolve("SHA256SUMS");
        if (Files.isSymbolicLink(manifestFile) || !Files.isRegularFile(manifestFile)) {
            throw invalid("备份校验清单不存在或不是普通文件");
        }
        byte[] manifest = Files.readAllBytes(manifestFile);
        Set<String> files = new LinkedHashSet<>();
        for (String line : new String(manifest, StandardCharsets.UTF_8).split("\\R")) {
            if (line.isBlank()) continue;
            String[] entry = line.split("  ", 2);
            if (entry.length != 2 || !entry[0].matches("[a-f0-9]{64}")) {
                throw invalid("备份校验清单格式无效");
            }
            Path file = root.resolve(entry[1]).normalize();
            if (!file.startsWith(root) || Files.isSymbolicLink(file) || !Files.isRegularFile(file)
                || !MoldApplicationMedia.hash(Files.readAllBytes(file)).equals(entry[0])) {
                throw invalid("备份完整性校验失败，未导入");
            }
            String relative = root.relativize(file).toString().replace('\\', '/');
            if (!files.add(relative)) throw invalid("备份校验清单包含重复文件");
        }
        return files;
    }

    private String manifestDigest(Path root) throws Exception {
        return MoldApplicationMedia.hash(Files.readAllBytes(root.resolve("SHA256SUMS")));
    }

    private void requireManifestFile(Set<String> files, String relativePath) {
        if (!files.contains(relativePath)) throw invalid("备份清单未包含 " + relativePath);
    }

    private boolean isCompleted(String digest) {
        return Boolean.TRUE.equals(repo.jdbc().queryForObject(
            "select exists(select 1 from plm_mold_import_job where manifest_sha256=? and completed_at is not null)",
            Boolean.class, digest));
    }

    private long importDatabaseSnapshots(Path root, String digest, Set<String> verifiedFiles,
                                         TransactionTemplate tx) throws Exception {
        Path database = root.resolve("database");
        if (!Files.isDirectory(database)) return 0;

        long imported = 0;
        try (var files = Files.list(database)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".ndjson")).toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                if (!verifiedFiles.contains(relative)) throw invalid("数据库快照未列入 SHA256SUMS：" + relative);
                String sourceFile = file.getFileName().toString().replaceFirst("\\.ndjson$", "");
                String[] source = sourceFile.split("__", 2);
                if (source.length != 2 || source[0].isBlank() || source[1].isBlank()) {
                    throw invalid("主数据文件名无效");
                }
                try (var lines = Files.lines(file, StandardCharsets.UTF_8)) {
                    for (String line : (Iterable<String>) lines::iterator) {
                        if (line.isBlank()) continue;
                        JsonNode row = json.readTree(line);
                        String key = text(row.path("id"));
                        if (key == null) key = MoldApplicationMedia.hash(line.getBytes(StandardCharsets.UTF_8));
                        String sourceKey = key;
                        tx.executeWithoutResult(status -> {
                            repo.jdbc().update("""
                                insert into plm_mold_source_snapshot_version
                                    (manifest_sha256,source_database,source_table,source_key,payload)
                                values(?,?,?,?,?::jsonb)
                                on conflict(manifest_sha256,source_database,source_table,source_key) do nothing
                                """, digest, source[0], source[1], sourceKey, line);
                            repo.jdbc().update("""
                                insert into plm_mold_master_snapshot
                                    (source_database,source_table,source_key,payload,manifest_sha256)
                                values(?,?,?,?::jsonb,?)
                                on conflict(source_database,source_table,source_key) do update
                                  set payload=excluded.payload,manifest_sha256=excluded.manifest_sha256
                                """, source[0], source[1], sourceKey, line, digest);
                        });
                        imported++;
                    }
                }
            }
        }
        return imported;
    }

    private int importProductCodeHistory(String digest) {
        return repo.jdbc().update("""
            with source_rows as (
                select manifest_sha256,source_database,source_table,source_key,payload,imported_at
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=?
            ), candidates as (
                select s.manifest_sha256,s.source_database,s.source_table,s.source_key,s.imported_at,
                       coalesce(nullif(btrim(s.payload->>'product_name'),''),nullif(btrim(s.payload->>'name'),''),
                                nullif(btrim(s.payload->>'series_name'),''),nullif(btrim(s.payload->>'mold_name'),''),
                                nullif(btrim(s.payload->>'mould_name'),'')) as source_name,
                       coalesce(nullif(btrim(s.payload->>'product_specific_code'),''),
                                nullif(btrim(s.payload->>'specific_code'),''),
                                nullif(btrim(s.payload->>'product_code_prefix'),''),
                                nullif(btrim(s.payload->>'mold_code_prefix'),''),
                                nullif(btrim(s.payload->>'product_code'),''),
                                nullif(btrim(s.payload->>'finished_product_code'),''),
                                nullif(btrim(s.payload->>'inventory_code'),''),
                                nullif(btrim(s.payload->>'mold_code'),''),nullif(btrim(s.payload->>'mould_code'),''),
                                nullif(btrim(s.payload->>'moldCode'),''),nullif(btrim(s.payload->>'mouldCode'),'')) as source_code,
                       candidate.specific_code
                  from source_rows s
                  cross join lateral (values
                    (case when upper(btrim(s.payload->>'product_specific_code')) ~ '^[A-Z]{2}$'
                          then upper(btrim(s.payload->>'product_specific_code')) end),
                    (case when upper(btrim(s.payload->>'specific_code')) ~ '^[A-Z]{2}$'
                          then upper(btrim(s.payload->>'specific_code')) end),
                    (case when upper(btrim(coalesce(s.payload->>'product_code_prefix',s.payload->>'mold_code_prefix')))
                                    ~ '^[MN][A-Z]{2}'
                          then substring(upper(coalesce(s.payload->>'product_code_prefix',s.payload->>'mold_code_prefix'))
                                         from '^[MN]([A-Z]{2})')
                          when upper(btrim(coalesce(s.payload->>'product_code_prefix',s.payload->>'mold_code_prefix')))
                                    ~ '^[A-Z]{2}$'
                          then upper(btrim(coalesce(s.payload->>'product_code_prefix',s.payload->>'mold_code_prefix'))) end),
                    (case when upper(btrim(coalesce(s.payload->>'product_code',s.payload->>'finished_product_code',
                                                  s.payload->>'inventory_code'))) ~ '^[MN][A-Z]{2}([0-9]|$)'
                          then substring(upper(coalesce(s.payload->>'product_code',s.payload->>'finished_product_code',
                                                        s.payload->>'inventory_code')) from '^[MN]([A-Z]{2})') end),
                    (case when upper(btrim(coalesce(s.payload->>'mold_code',s.payload->>'mould_code',
                                                  s.payload->>'moldCode',s.payload->>'mouldCode'))) ~ '^M[A-Z]{2}(10|20)'
                          then substring(upper(coalesce(s.payload->>'mold_code',s.payload->>'mould_code',
                                                        s.payload->>'moldCode',s.payload->>'mouldCode')) from '^M([A-Z]{2})') end)
                  ) candidate(specific_code)
                 where candidate.specific_code is not null
                union all
                select s.manifest_sha256,s.source_database,s.source_table,s.source_key,s.imported_at,
                       coalesce(nullif(btrim(s.payload->>'product_name'),''),nullif(btrim(s.payload->>'name'),''),
                                nullif(btrim(s.payload->>'series_name'),''),nullif(btrim(s.payload->>'mold_name'),''),
                                nullif(btrim(s.payload->>'mould_name'),'')),
                       coalesce(nullif(btrim(s.payload->>'generated_codes'),''),
                                nullif(btrim(s.payload->>'generatedCodes'),'')),
                       (regexp_matches(upper(coalesce(s.payload->>'generated_codes',s.payload->>'generatedCodes','')),
                                       'M([A-Z]{2})(10|20)([0-9]{4}|[DJH][0-9]{4})','g'))[1]
                  from source_rows s
                 where coalesce(s.payload->>'generated_codes',s.payload->>'generatedCodes','')<>'')
            )
            insert into plm_product_code_history
                (manifest_sha256,source_database,source_table,source_key,specific_code,source_name,source_code,imported_at)
            select distinct on (manifest_sha256,source_database,source_table,source_key,specific_code)
                   manifest_sha256,source_database,source_table,source_key,specific_code,
                   left(source_name,255),left(source_code,512),imported_at
              from candidates
             where specific_code ~ '^[A-Z]{2}$'
             order by manifest_sha256,source_database,source_table,source_key,specific_code,source_code
            on conflict(manifest_sha256,source_database,source_table,source_key,specific_code) do nothing
            """, digest);
    }

    private int importPhoneAliases(String digest) {
        return repo.jdbc().update("""
            with source_rows as (
                select source_database,source_table,source_key,payload,
                       coalesce(nullif(btrim(payload->>'code'),''),nullif(btrim(payload->>'phone_code'),''),
                                nullif(btrim(payload->>'model_code'),''),nullif(btrim(payload->>'phoneModelCode'),'')) as phone_code,
                       coalesce(nullif(btrim(payload->>'name'),''),nullif(btrim(payload->>'model_name'),''),
                                nullif(btrim(payload->>'phone_model'),''),nullif(btrim(payload->>'phoneModel'),''),
                                nullif(btrim(payload->>'modelName'),'')) as source_name
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=? and lower(source_table) in ('model','models','phone','phones','phone_model','phone_models')
            )
            insert into plm_mold_model_alias(source_database,source_id,phone_code,normalized_name,source_name,payload)
            select source_database,source_key,phone_code,
                       lower(regexp_replace(btrim(source_name),'[[:space:]]+',' ','g')),source_name,payload
              from source_rows
             where phone_code~'^[0-9]{4}$' and length(source_name) between 1 and 255
               and lower(coalesce(payload->>'status','1')) not in ('0','disabled','inactive','false','deleted')
            on conflict(source_database,source_id) do nothing
            """, digest);
    }

    private int importPhoneCodeItems() {
        return repo.jdbc().update("""
            insert into plm_code_item(code_type,code_value,code_name,status,sort_order,created_by,updated_by)
            select 'phone_model',a.phone_code,min(a.source_name),'enabled',0,'mold-master-import','mold-master-import'
              from plm_mold_model_alias a
             where not exists(select 1 from plm_code_item c where c.code_type='phone_model' and
                    (c.code_value=a.phone_code or lower(btrim(c.code_name))=a.normalized_name))
               and not exists(select 1 from plm_mold_model_alias b
                               where b.normalized_name=a.normalized_name and b.phone_code<>a.phone_code)
             group by a.phone_code
            having count(distinct a.normalized_name)=1
            on conflict do nothing
            """);
    }

    private int importPhoneBrands(String digest) {
        return repo.jdbc().update("""
            with source_brands as (
                select distinct coalesce(nullif(btrim(payload->>'brand_name'),''),nullif(btrim(payload->>'brand'),''),
                       nullif(btrim(payload->>'phone_brand'),''),nullif(btrim(payload->>'brandName'),''),
                       nullif(btrim(payload->>'phoneBrandName'),'')) as brand_name
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=? and lower(source_table) in ('model','models','phone','phones','phone_model','phone_models')
            )
            insert into plm_phone_brand(name,status,source_system,source_snapshot,created_by,updated_by)
            select brand_name,'enabled','legacy_import',jsonb_build_object('manifestSha256',?),'mold-master-import','mold-master-import'
              from source_brands
             where brand_name is not null and length(brand_name) between 1 and 128
            on conflict(lower(btrim(name))) do nothing
            """, digest, digest);
    }

    private int importPhoneMembers(String digest) {
        return repo.jdbc().update("""
            with source_rows as (
                select a.source_database,a.source_id,a.phone_code,a.normalized_name,a.source_name,a.payload,
                       coalesce(nullif(btrim(a.payload->>'brand_name'),''),nullif(btrim(a.payload->>'brand'),''),
                                nullif(btrim(a.payload->>'phone_brand'),''),nullif(btrim(a.payload->>'brandName'),''),
                                nullif(btrim(a.payload->>'phoneBrandName'),'')) as brand_name
                  from plm_mold_model_alias a
                  join plm_mold_source_snapshot_version s
                    on s.source_database=a.source_database and s.source_key=a.source_id
                   and s.manifest_sha256=?
                 where lower(s.source_table) in ('model','models','phone','phones','phone_model','phone_models')
            ), eligible as (
                select s.*
                  from source_rows s
                 where s.brand_name is not null and length(s.brand_name) between 1 and 128
                   and not exists(select 1 from plm_mold_model_alias a
                                   where a.normalized_name=s.normalized_name and a.phone_code<>s.phone_code)
                   and not exists(select 1 from plm_mold_model_alias a
                                   where a.phone_code=s.phone_code and a.normalized_name<>s.normalized_name)
            )
            insert into plm_phone_model_member
                (brand_id,model_name,aliases,code_item_id,status,network_type,source_system,source_record_id,
                 source_snapshot,created_by,updated_by)
            select b.id,e.source_name,'{}'::text[],c.code_item_id,'enabled',
                   case when upper(coalesce(e.payload->>'network_type',e.payload->>'networkType','')) like '%4G%'
                              and upper(coalesce(e.payload->>'network_type',e.payload->>'networkType','')) not like '%5G%' then '4G'
                        when upper(coalesce(e.payload->>'network_type',e.payload->>'networkType','')) like '%5G%'
                              and upper(coalesce(e.payload->>'network_type',e.payload->>'networkType','')) not like '%4G%' then '5G'
                        else null end,
                   'legacy_import',md5(e.source_database||':'||e.source_id),
                   jsonb_build_object('manifestSha256',?,'sourceDatabase',e.source_database,
                       'sourceId',e.source_id,'originalPayload',e.payload),
                   'mold-master-import','mold-master-import'
              from eligible e
              join plm_phone_brand b on lower(btrim(b.name))=lower(btrim(e.brand_name)) and b.status='enabled'
              join plm_code_item c on c.code_type='phone_model' and c.code_value=e.phone_code
                   and lower(btrim(c.code_name))=e.normalized_name and c.status='enabled' and c.deleted_flag=0
             where not exists(select 1 from plm_phone_model_member m
                               where m.brand_id=b.id and lower(btrim(m.model_name))=e.normalized_name and m.deleted_flag=0)
               and not exists(select 1 from plm_phone_model_member m
                               where m.code_item_id=c.code_item_id and m.deleted_flag=0)
            on conflict do nothing
            """, digest, digest);
    }

    private int importMoldDirectoryRows(String digest) {
        return repo.jdbc().update("""
            with source_rows as (
                select source_database,source_table,source_key,payload,
                       coalesce(nullif(btrim(payload->>'mold_code'),''),nullif(btrim(payload->>'mould_code'),''),
                                nullif(btrim(payload->>'moldCode'),''),nullif(btrim(payload->>'mouldCode'),''),
                                nullif(btrim(payload->>'code'),'')) as mold_code,
                       coalesce(nullif(btrim(payload->>'mold_name'),''),nullif(btrim(payload->>'mould_name'),''),
                                nullif(btrim(payload->>'moldName'),''),nullif(btrim(payload->>'mouldName'),''),
                                nullif(btrim(payload->>'name'),'')) as mold_name,
                       coalesce(nullif(btrim(payload->>'key_code'),''),nullif(btrim(payload->>'keyCode'),'')) as key_code
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=? and lower(source_table) in ('mould','moulds','mold','molds','mold_code','mould_code')
            ), normalized as (
                select source_database,source_table,source_key,payload,mold_code,mold_name,key_code,
                       upper(btrim(mold_code)) as normalized_code,
                       substring(upper(btrim(mold_code)) from '^M([A-Z]{2})') as specific_code
                  from source_rows
                 where mold_code is not null and mold_name is not null
            ), consistent_codes as (
                select normalized_code
                  from normalized
                 group by normalized_code
                having count(distinct concat_ws(chr(31),lower(btrim(mold_name)),coalesce(key_code,'')))=1
            ), resolved as (
                select n.*,p.product_id,
                       case when lower(coalesce(n.payload->>'status','active')) in ('0','disabled','inactive','false','deleted')
                                 or coalesce(n.payload->>'deleted_flag','0')='1' then 'disabled' else 'active' end as mold_status,
                       row_number() over(partition by n.normalized_code order by n.source_database,n.source_table,n.source_key) as ordinal
                  from normalized n
                  join consistent_codes c on c.normalized_code=n.normalized_code
                  join plm_product p on p.product_type='product_line' and p.deleted_flag=0
                       and coalesce(p.status,'') not in ('archived','abandoned')
                       and coalesce(p.lock_status,'') not in ('frozen','abandoned')
                       and upper(btrim(p.product_specific_code))=n.specific_code
                 where n.normalized_code ~ '^M[A-Z]{2}(10|20)([0-9]{4}|[DJH][0-9]{4})?$'
                   and (select count(*) from plm_product exact_line
                         where exact_line.product_type='product_line' and exact_line.deleted_flag=0
                           and upper(btrim(exact_line.product_specific_code))=n.specific_code
                           and coalesce(exact_line.status,'') not in ('archived','abandoned')
                           and coalesce(exact_line.lock_status,'') not in ('frozen','abandoned'))=1
            )
            insert into plm_product_mold_code
                (product_id,mold_code,mold_prefix,product_code_prefix,product_specific_code,mold_name,key_code,
                 source_file,status,created_by,updated_by)
            select product_id,mold_code,left(mold_code,5),'N'||specific_code,specific_code,mold_name,key_code,
                   'legacy-import:'||?,mold_status,'mold-master-import','mold-master-import'
              from resolved r
             where ordinal=1
               and not exists(select 1 from plm_product_mold_code existing
                               where upper(btrim(existing.mold_code))=r.normalized_code)
            on conflict (mold_code) do nothing
            """, digest, digest);
    }

    private Map<String, Long> recordConflicts(String digest) {
        JdbcTemplate jdbc = repo.jdbc();
        jdbc.update(phoneConflictSql(), digest, digest);
        jdbc.update(sourceRevisionConflictSql(), digest, digest);
        jdbc.update(productConflictSql(), digest, digest);
        jdbc.update(moldNameConflictSql(), digest, digest);
        jdbc.update(moldLineConflictSql(), digest, digest);
        jdbc.update(moldExistingConflictSql(), digest, digest);

        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.queryForList("""
            select conflict_type,count(*) as count
              from plm_mold_import_conflict
             where manifest_sha256=?
             group by conflict_type order by conflict_type
            """, digest).forEach(row -> counts.put((String) row.get("conflict_type"),
                ((Number) row.get("count")).longValue()));
        return counts;
    }

    private String phoneConflictSql() {
        return """
            with phone_rows as (
                select source_database,source_table,source_key,
                       coalesce(nullif(btrim(payload->>'code'),''),nullif(btrim(payload->>'phone_code'),''),
                                nullif(btrim(payload->>'model_code'),''),nullif(btrim(payload->>'phoneModelCode'),'')) as phone_code,
                       lower(regexp_replace(btrim(coalesce(nullif(payload->>'name',''),nullif(payload->>'model_name',''),
                                nullif(payload->>'phone_model',''),nullif(payload->>'phoneModel',''),nullif(payload->>'modelName',''))),
                                '[[:space:]]+',' ','g')) as normalized_name
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=? and lower(source_table) in ('model','models','phone','phones','phone_model','phone_models')
            ), conflict_groups as (
                select 'phone_name_multiple_codes' as conflict_type,normalized_name as identity_key,
                       jsonb_build_object('normalizedName',normalized_name,'phoneCodes',array_agg(distinct phone_code)) as details
                  from phone_rows where phone_code~'^[0-9]{4}$' and normalized_name is not null
                 group by normalized_name having count(distinct phone_code)>1
                union all
                select 'phone_code_multiple_names',phone_code,
                       jsonb_build_object('phoneCode',phone_code,'modelNames',array_agg(distinct normalized_name))
                  from phone_rows where phone_code~'^[0-9]{4}$' and normalized_name is not null
                 group by phone_code having count(distinct normalized_name)>1
            )
            insert into plm_mold_import_conflict
                (manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key,details)
            select ?,p.source_database,p.source_table,p.source_key,c.conflict_type,c.identity_key,c.details
              from phone_rows p join conflict_groups c
                on (c.conflict_type='phone_name_multiple_codes' and p.normalized_name=c.identity_key)
                or (c.conflict_type='phone_code_multiple_names' and p.phone_code=c.identity_key)
            on conflict(manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key) do nothing
            """;
    }

    private String sourceRevisionConflictSql() {
        return """
            with changed as (
                select source_database,source_table,source_key,
                       jsonb_agg(distinct jsonb_build_object('manifestSha256',manifest_sha256,'payload',payload)) as versions
                  from plm_mold_source_snapshot_version
                 group by source_database,source_table,source_key
                having count(distinct payload::text)>1
            )
            insert into plm_mold_import_conflict
                (manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key,details)
            select ?,s.source_database,s.source_table,s.source_key,'source_record_changed_between_imports',s.source_key,c.versions
              from plm_mold_source_snapshot_version s
              join changed c using(source_database,source_table,source_key)
             where s.manifest_sha256=?
            on conflict(manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key) do nothing
            """;
    }

    private String productConflictSql() {
        return """
            with products as (
                select source_database,source_table,source_key,
                       coalesce(nullif(upper(btrim(payload->>'product_specific_code')),''),
                                nullif(upper(btrim(payload->>'specific_code')),''),
                                substring(upper(coalesce(payload->>'product_code_prefix',payload->>'mold_code_prefix')) from '^[MN]([A-Z]{2})'),
                                substring(upper(payload->>'product_code') from '^[MN]([A-Z]{2})[0-9]')) as specific_code,
                       lower(regexp_replace(btrim(coalesce(payload->>'product_name',payload->>'name',payload->>'series_name')),
                                '[[:space:]]+',' ','g')) as normalized_name,
                       payload
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=? and lower(source_table) in
                       ('product','products','product_line','product_lines','model_product','model_product_v2')
            ), duplicate_groups as (
                select 'product_specific_code_multiple_products' as conflict_type,
                       specific_code as identity_key,
                       jsonb_build_object('specificCode',specific_code,
                           'productNames',array_agg(distinct normalized_name)) as details
                  from products
                 where specific_code~'^[A-Z]{2}$' and normalized_name is not null
                 group by specific_code having count(distinct normalized_name)>1
                union all
                select 'product_name_multiple_specific_codes',normalized_name,
                       jsonb_build_object('productName',normalized_name,
                           'specificCodes',array_agg(distinct specific_code))
                  from products
                 where specific_code~'^[A-Z]{2}$' and normalized_name is not null
                 group by normalized_name having count(distinct specific_code)>1
            )
            insert into plm_mold_import_conflict
                (manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key,details)
            select ?,p.source_database,p.source_table,p.source_key,d.conflict_type,d.identity_key,d.details
              from products p join duplicate_groups d
                on (d.conflict_type='product_specific_code_multiple_products' and p.specific_code=d.identity_key)
                or (d.conflict_type='product_name_multiple_specific_codes' and p.normalized_name=d.identity_key)
            on conflict(manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key) do nothing
            """;
    }

    private String moldNameConflictSql() {
        return """
            with molds as (
                select source_database,source_table,source_key,
                       upper(btrim(coalesce(nullif(payload->>'mold_code',''),nullif(payload->>'mould_code',''),
                           nullif(payload->>'moldCode',''),nullif(payload->>'mouldCode',''),nullif(payload->>'code','')))) as normalized_code,
                       lower(regexp_replace(btrim(coalesce(payload->>'mold_name',payload->>'mould_name',
                           payload->>'moldName',payload->>'mouldName',payload->>'name')),'[[:space:]]+',' ','g')) as normalized_name
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=? and lower(source_table) in ('mould','moulds','mold','molds','mold_code','mould_code')
            ), duplicate_groups as (
                select normalized_code,jsonb_build_object('moldNames',array_agg(distinct normalized_name)) as details
                  from molds where normalized_code is not null and normalized_name is not null
                 group by normalized_code having count(distinct normalized_name)>1
            )
            insert into plm_mold_import_conflict
                (manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key,details)
            select ?,m.source_database,m.source_table,m.source_key,'mold_code_multiple_names',m.normalized_code,d.details
              from molds m join duplicate_groups d using(normalized_code)
            on conflict(manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key) do nothing
            """;
    }

    private String moldLineConflictSql() {
        return """
            with molds as (
                select source_database,source_table,source_key,payload,
                       upper(btrim(coalesce(nullif(payload->>'mold_code',''),nullif(payload->>'mould_code',''),
                           nullif(payload->>'moldCode',''),nullif(payload->>'mouldCode',''),nullif(payload->>'code','')))) as normalized_code,
                       substring(upper(coalesce(nullif(payload->>'mold_code',''),nullif(payload->>'mould_code',''),
                           nullif(payload->>'moldCode',''),nullif(payload->>'mouldCode',''),nullif(payload->>'code',''))) from '^M([A-Z]{2})') as specific_code
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=? and lower(source_table) in ('mould','moulds','mold','molds','mold_code','mould_code')
            ), conflicts as (
                select m.*,
                       (select count(*) from plm_product p where p.product_type='product_line' and p.deleted_flag=0
                         and upper(btrim(p.product_specific_code))=m.specific_code
                         and coalesce(p.status,'') not in ('archived','abandoned')
                         and coalesce(p.lock_status,'') not in ('frozen','abandoned')) as product_count
                  from molds m
                 where m.normalized_code~'^M[A-Z]{2}(10|20)([0-9]{4}|[DJH][0-9]{4})?$'
            )
            insert into plm_mold_import_conflict
                (manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key,details)
            select ?,source_database,source_table,source_key,
                   case when product_count=0 then 'mold_product_line_missing' else 'mold_product_line_ambiguous' end,
                   normalized_code,jsonb_build_object('moldCode',normalized_code,'productSpecificCode',specific_code,'matchingProductLines',product_count)
              from conflicts where product_count<>1
            on conflict(manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key) do nothing
            """;
    }

    private String moldExistingConflictSql() {
        return """
            with molds as (
                select source_database,source_table,source_key,payload,
                       coalesce(nullif(btrim(payload->>'mold_code'),''),nullif(btrim(payload->>'mould_code'),''),
                                nullif(btrim(payload->>'moldCode'),''),nullif(btrim(payload->>'mouldCode'),''),
                                nullif(btrim(payload->>'code'),'')) as mold_code,
                       coalesce(nullif(btrim(payload->>'mold_name'),''),nullif(btrim(payload->>'mould_name'),''),
                                nullif(btrim(payload->>'moldName'),''),nullif(btrim(payload->>'mouldName'),''),
                                nullif(btrim(payload->>'name'),'')) as mold_name,
                       coalesce(nullif(btrim(payload->>'key_code'),''),nullif(btrim(payload->>'keyCode'),'')) as key_code
                  from plm_mold_source_snapshot_version
                 where manifest_sha256=? and lower(source_table) in ('mould','moulds','mold','molds','mold_code','mould_code')
            )
            insert into plm_mold_import_conflict
                (manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key,details)
            select ?,m.source_database,m.source_table,m.source_key,'mold_code_conflicts_with_plm',upper(btrim(m.mold_code)),
                   jsonb_build_object('sourceName',m.mold_name,'sourceKeyCode',m.key_code,
                       'plmProductId',existing.product_id,'plmName',existing.mold_name,'plmKeyCode',existing.key_code)
              from molds m join plm_product_mold_code existing
                on upper(btrim(existing.mold_code))=upper(btrim(m.mold_code))
             where coalesce(existing.mold_name,'')<>coalesce(m.mold_name,'')
                or coalesce(existing.key_code,'')<>coalesce(m.key_code,'')
            on conflict(manifest_sha256,source_database,source_table,source_key,conflict_type,identity_key) do nothing
            """;
    }

    private long countHistoricalPrefixes(String digest) {
        Long count = repo.jdbc().queryForObject("""
            select count(*) from plm_mold_source_snapshot_version
             where manifest_sha256=? and lower(source_table) in ('mould','moulds','mold','molds','mold_code','mould_code')
               and upper(btrim(coalesce(payload->>'mold_code',payload->>'mould_code',payload->>'moldCode',
                                        payload->>'mouldCode',payload->>'code',''))) ~ '^M[A-Z]{2}(10|20)$'
            """, Long.class, digest);
        return count == null ? 0 : count;
    }

    private int importApprovalInstances(Path backup, String process, JsonNode schema,
                                        TransactionTemplate tx) throws Exception {
        int count = 0;
        try (var lines = Files.lines(backup.resolve("instances.ndjson"), StandardCharsets.UTF_8)) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (line.isBlank()) continue;
                JsonNode record = json.readTree(line);
                if (!process.equals(record.path("processCode").asText())) throw invalid("备份正式流程码不符");
                tx.executeWithoutResult(status -> {
                    long id = repo.ingest(process, record.path("instanceId").asText(), record.path("detail"),
                        schema, record.path("originator"), record.path("department"));
                    media.importFiles(id, record.path("media"), backup);
                    String userId = text(record.path("originator").path("userid"));
                    if (userId != null) {
                        repo.jdbc().update("""
                            insert into plm_mold_dingtalk_directory(user_id,display_name,departments)
                            values(?,?,?::jsonb)
                            on conflict(user_id) do update set display_name=excluded.display_name,
                                departments=excluded.departments,fetched_at=now()
                            """, userId, text(record.path("originator").path("name")),
                            repo.json(record.path("originator").path("dept_id_list")));
                    }
                });
                count++;
            }
        }
        return count;
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull()) return null;
        String value = node.asText();
        return value == null || value.isBlank() ? null : value;
    }
}
