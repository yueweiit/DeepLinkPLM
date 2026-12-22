package com.yuewei.plm.module.attachment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.module.attachment.entity.Attachment;
import com.yuewei.plm.module.attachment.repository.AttachmentRepository;
import com.yuewei.plm.module.attachment.vo.AttachmentVO;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Executes the real library projection and migration against an isolated, loopback PostgreSQL. */
@EnabledIfEnvironmentVariable(named="PLM_REFERENCE_BROWSER_TEST_URL", matches="jdbc:postgresql://127\\.0\\.0\\.1:15443/plm_reference_qa\\?currentSchema=plm")
class DocumentLibraryPostgresTest {
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager manager;
    private TransactionStatus transaction;
    private DocumentService service;
    private PilotAccessService access;

    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource(System.getenv("PLM_REFERENCE_BROWSER_TEST_URL"), "postgres",
            System.getenv("PLM_REFERENCE_BROWSER_TEST_PASSWORD"));
        jdbc = new JdbcTemplate(ds);
        manager = new DataSourceTransactionManager(ds);
        transaction = manager.getTransaction(new DefaultTransactionDefinition());
        jdbc.execute("""
            create schema gallery_qa;
            set local search_path=gallery_qa,public;
            create table sys_user(user_id bigint primary key);
            create table plm_attachment(attachment_id bigint primary key, family_id bigint, owner_object_type text default 'Document',
                owner_object_id bigint, file_category text, file_ext text, original_file_name text, remark text, timeline_node_key text,
                deleted_flag int default 0, released_at timestamp, created_at timestamp default now(), updated_at timestamp,
                created_by text default 'engineer', updated_by text);
            create table plm_product(product_id bigint, parent_product_id bigint, product_name text, product_code text, product_type text,
                model text,color text,finished_product_code text,deleted_flag int default 0);
            create table plm_collaboration_item(item_id bigint,engraved_code text,phone_model_code text,mold_name text,style_name text,
                compatible_models text,product_line_id bigint,deleted_flag int default 0);
            create table plm_collaboration_mold_set(mold_set_id bigint,item_id bigint,set_name text,set_no int,deleted_flag int default 0);
            create table plm_collaboration_mold_part(mold_set_id bigint,part_type text,original_mold_code text,product_mold_code_id bigint);
            create table plm_product_mold_code(product_mold_code_id bigint,product_id bigint,mold_code text,mold_name text,key_code text,deleted_flag int default 0);
            create table plm_mold_code_source(source_code_id bigint,source_system text,mold_code text,mold_name text,
                part_type text,specifications text,source_disabled boolean);
            create table plm_partner_record(record_id bigint,code text,name text,kind text,version bigint default 1,status text default 'draft',
                updated_at timestamp default now(),data jsonb default '{}',supplier_code text,deleted_flag int default 0);
            create table plm_partner_file(record_id bigint,attachment_id bigint,purpose text);
            create table plm_partner_event(record_id bigint,action text,data jsonb);
            create table plm_partner_selection_row(row_id uuid,record_id bigint,row_version bigint,sort_order bigint,data jsonb,confirmed boolean);
            create table plm_partner_quote_line(line_id uuid,record_id bigint,row_version bigint,sort_order bigint,data jsonb);
            create table plm_partner_catalog_style(style_id bigint,code text,supplier_code text,supplier_style_number integer);
            create table plm_partner_catalog_style_source(source_kind text,record_id bigint,row_id uuid,style_id bigint);
            create table plm_supplier_profile(supplier_id bigserial,supplier_code text,supplier_name text,data jsonb,deleted_flag int default 0);
            create table plm_partner_file_job(job_id uuid,record_id bigint,kind text,status text);
            create table plm_partner_file_job_image(job_id uuid,row_id uuid,attachment_id bigint,image_name text);
            create table plm_document_reference(family_id bigint,object_type text,object_id bigint,part_type text);
            create table plm_document_reference_history(family_id bigint,changed_at timestamp,actor_name text,history_id bigint);
            """);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V20261201_1600__document_classification.sql")).execute(ds);
        jdbc.execute("""
            insert into sys_user values (7);
            insert into plm_supplier_profile(supplier_code,supplier_name,data) values
              ('SUP-XX','广东喜中喜科技有限公司','{"shortName":"喜中喜"}'), ('SUP-OTHER','喜中喜','{}');
            insert into plm_partner_record(record_id,code,name,kind,supplier_code) values
              (10,'SQ-001336','供方原表','supplier_quote','SUP-XX'),(11,'SL-001341','选品表','selection','SUP-XX'),
              (12,'SQ-001500','另一个供应商','supplier_quote','SUP-OTHER');
            insert into plm_product(product_id,product_name,product_code,product_type) values (90,'透甲 2.0','PRD-90','product_line');
            insert into plm_attachment(attachment_id,family_id,owner_object_type,owner_object_id,file_category,file_ext,original_file_name,released_at) values
              (101,null,'Document',101,'sample_image','png','封面.png',now()),
              (110,101,'Document',101,'sample_image','png','封面 V2.png',null),
              (102,null,'Document',102,'sample_image','png','附图.png',null),
              (103,null,'Document',103,'sample_image','png','图片 1.png',null),
              (104,null,'Project',90,'sample_image','jpg','开发图.jpg',null),
              (105,null,'Document',105,'drawing','png','装配尺寸.png',null),
              (106,null,'Document',106,'other','xlsx','选品表-1341.xlsx',null),
              (107,null,'Document',107,'testing','png','测试图片.png',null),
              (108,null,'Document',108,'other','step','壳体.step',null),
              (109,null,'Document',109,'sample_image','png','另一款.png',null),
              (111,null,'Document',111,'sample_image','png','另一相册.png',null),
              (112,null,'Document',112,'render_3d','pdf','效果图.pdf',null),
              (113,null,'Document',113,'other','png','文件名只有实物图片.png',null),
              (114,null,'Document',114,'other','docx','说明书.docx',null);
            insert into plm_partner_file values (10,101,'photo'),(10,110,'photo'),(11,102,'photo'),
                (10,103,'photo'),(11,106,'cooperation_cost'),(10,109,'photo'),(12,111,'photo'),(11,114,'material');
            insert into plm_partner_quote_line values
              ('10000000-0000-0000-0000-000000000001',10,1,1,'{"name":"防水袋","refs":[{"id":"103"}]}'),
              ('10000000-0000-0000-0000-000000000002',10,1,2,'{"name":"相机套","refs":[{"id":109}]}'),
              ('10000000-0000-0000-0000-000000000003',12,1,1,'{"name":"另一个款式"}');
            insert into plm_partner_selection_row values
              ('20000000-0000-0000-0000-000000000001',11,1,1,'{"name":"防水袋","supplierCode":"SUP-XX","modelSheetRefs":[{"id":102}]}',false);
            insert into plm_partner_catalog_style(style_id,code,supplier_code) values (201,'CP-000201','SUP-XX');
            insert into plm_partner_catalog_style_source values
              ('quote',10,'10000000-0000-0000-0000-000000000001',201),
              ('selection',11,'20000000-0000-0000-0000-000000000001',201);
            insert into plm_partner_file_job values ('30000000-0000-0000-0000-000000000001',10,'import','committed');
            insert into plm_partner_file_job_image values
              ('30000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001',101,'实物图片-图片 1'),
              ('30000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000002',109,'实物图片-图片 2');
            insert into plm_partner_event values (12,'catalog_photo','{"rowId":"10000000-0000-0000-0000-000000000003","fileId":111}');
            """);
        access = mock(PilotAccessService.class);
        when(access.visibleSqlClause(anyString(),anyString())).thenReturn("true");
        when(access.access()).thenReturn(new PilotAccessService.Access(new CurrentUser(7L,"engineer","QA",true),"administrator",List.of("*"),true,true));
        when(access.actorId()).thenReturn(7L);
        var repository=mock(AttachmentRepository.class);
        when(repository.selectById(101L)).thenReturn(file(101));
        when(repository.selectById(103L)).thenReturn(file(103));
        when(repository.selectBatchIds(anyCollection())).thenAnswer(call ->
            ((java.util.Collection<Long>)call.getArgument(0)).stream().map(this::file).toList());
        service = new DocumentService(jdbc,repository,mock(AttachmentService.class),access,new ObjectMapper());
    }

    private Attachment file(long id) {
        return jdbc.queryForObject("select * from plm_attachment where attachment_id=?", (rs,n) -> {
            var file=new Attachment();
            file.setAttachmentId(id);file.setOriginalFileName(rs.getString("original_file_name"));
            file.setFileExt(rs.getString("file_ext"));file.setFileCategory(rs.getString("file_category"));
            file.setOwnerObjectType(rs.getString("owner_object_type"));file.setDeletedFlag(rs.getInt("deleted_flag"));
            return file;
        },id);
    }

    @AfterEach void rollback() { if (transaction!=null && !transaction.isCompleted()) manager.rollback(transaction); }

    private DocumentService.Query query(String section) {
        var query=new DocumentService.Query();query.setSection(section);return query;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> content(Map<String,Object> response) { return (List<Map<String,Object>>)response.get("content"); }

    @Test void sectionsUseBusinessEvidenceWhileOldEntryStillFindsEveryFamily() {
        assertThat(service.page(query(null))).containsEntry("totalElements",13L).doesNotContainKey("pendingCount");
        assertThat(content(service.page(query("engineering")))).extracting(r->r.get("usage"))
            .containsExactlyInAnyOrder("drawing_2d","model_3d","render");
        assertThat(content(service.page(query("documents")))).extracting(r->r.get("usage"))
            .containsExactlyInAnyOrder("selection_sheet","testing","document");
        assertThat(content(service.page(query("pending")))).extracting(r->r.get("familyId"))
            .containsExactlyInAnyOrder(103L,113L);
    }

    @Test void separateSupplierCodesAndWholeStylePagesKeepClutterOutOfAlbums() {
        var albums=query("photos");albums.setOrigin("supplier");
        assertThat(service.photoAlbums(albums)).containsEntry("totalElements",2L).containsEntry("photoCount",4L);
        albums.setKeyword("广东喜中喜科技有限公司");
        var entry=content(service.photoAlbums(albums)).get(0);
        assertThat(entry).containsEntry("name","喜中喜").containsEntry("albumKey","SUP-XX").containsEntry("styleCount",2L);
        albums.setKeyword("CP-000201");assertThat(service.photoAlbums(albums)).containsEntry("photoCount",2L);
        var album=query("photos");album.setOrigin("supplier");album.setAlbumKey("SUP-XX");album.setSize(1);
        var first=service.page(album);album.setPage(2);var second=service.page(album);
        assertThat(first).containsEntry("styleCount",2L).containsEntry("totalPages",2L);
        var paired=List.of(content(first),content(second)).stream().filter(rows->rows.size()==2).findFirst().orElseThrow();
        assertThat(paired).extracting(r->r.get("usage")).containsExactly("physical_photo","source_photo");
        assertThat(paired).extracting(r->r.get("styleKey")).containsOnly("style:201");
        assertThat(paired.get(0)).containsEntry("versionCount",2L);
        albums.setOrigin("project");albums.setKeyword(null);
        assertThat(content(service.photoAlbums(albums)).get(0)).containsEntry("albumKey","90").containsEntry("name","透甲 2.0");
    }

    @Test void scopedReadsUseOnlyVisibleVersionsAndOwnerEvidence() {
        when(access.visibleSqlClause("file","a.attachment_id")).thenReturn("a.attachment_id in (101,102,103,104)");
        when(access.visibleSqlClause("partner","p.record_id")).thenReturn("p.record_id=10");
        when(access.visibleSqlClause("partner","r.record_id")).thenReturn("r.record_id=10");
        when(access.visibleSqlClause("product","p.product_id")).thenReturn("false");
        when(access.visibleSqlClause("supplier_profile","sup.supplier_id")).thenReturn("false");
        var q=query("photos");q.setOrigin("supplier");
        assertThat(service.photoAlbums(q)).containsEntry("photoCount",1L).containsEntry("pendingCount",3L);
        assertThat(content(service.photoAlbums(q)).get(0)).containsEntry("name","SUP-XX").containsEntry("fullName","SUP-XX");
        q.setAlbumKey("SUP-XX");
        var rows=content(service.page(q));assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("versionCount",1L);
        assertThatThrownBy(()->service.classify(101,new DocumentService.ClassificationEdit("testing",0L,false))).hasMessageContaining("已变化");
        q.setAlbumKey("SUP-OTHER");assertThat(content(service.page(q))).isEmpty();
    }

    @Test void intermediateVersionLinksArePreservedAndProjectPhotosArePaged() {
        jdbc.update("update plm_partner_file_job_image set attachment_id=110 where attachment_id=101");
        jdbc.update("insert into plm_attachment(attachment_id,family_id,file_category,file_ext,original_file_name) values (115,101,'sample_image','png','封面 V3.png')");
        var q=query("photos");q.setOrigin("supplier");q.setAlbumKey("SUP-XX");q.setKeyword("封面");
        assertThat(content(service.page(q)).get(0)).containsEntry("usage","physical_photo").containsEntry("versionCount",3L);
        jdbc.update("insert into plm_attachment(attachment_id,owner_object_type,owner_object_id,file_category,file_ext,original_file_name) select id,'Project',90,'sample_image','jpg','开发图.jpg' from generate_series(150,174) id");
        q.setOrigin("project");q.setAlbumKey("90");q.setKeyword(null);q.setSize(12);
        var result=service.page(q);
        assertThat(result).containsEntry("totalElements",26L).containsEntry("totalPages",3L);
        assertThat(content(result)).hasSize(12);
    }

    @Test void sharedPhotosStayUniqueAndCanBeFoundByEitherLinkedStyle() {
        jdbc.update("""
            update plm_partner_quote_line set data=jsonb_set(data,'{refs}','[{"id":109},{"id":101}]')
            where line_id='10000000-0000-0000-0000-000000000002'
            """);
        var q=query("photos");q.setOrigin("supplier");q.setAlbumKey("SUP-XX");
        assertThat(content(service.page(q)).stream().filter(row->row.get("familyId").equals(101L)).toList())
            .singleElement().satisfies(row -> assertThat(row).containsEntry("sharedStyle",true));
        q.setKeyword("相机套");
        assertThat(content(service.page(q))).extracting(row->row.get("familyId")).containsExactlyInAnyOrder(101L,109L);
        assertThat(content(service.photoAlbums(q)).get(0)).containsEntry("photoCount",2L).containsEntry("styleCount",null);
    }

    @Test void batchedProjectLinksAndVersionSelectionPreserveVisibleIdentity() {
        jdbc.update("insert into plm_product(product_id,product_name,product_code,product_type) values (91,'另一项目','PRD-91','product_line')");
        jdbc.update("""
            insert into plm_attachment(attachment_id,file_category,file_ext,original_file_name) values
                (115,'sample_image','png','独立项目照片.png'), (116,'sample_image','png','归属不明照片.png');
            insert into plm_document_reference values (115,'product',90,'ALL'),(116,'product',90,'ALL'),(116,'product',91,'ALL');
            """);
        var project=query("photos");project.setOrigin("project");project.setAlbumKey("90");
        assertThat(content(service.page(project))).extracting(row->row.get("familyId")).containsExactlyInAnyOrder(104L,115L);
        assertThat(content(service.page(query("pending")))).anyMatch(row->row.get("familyId").equals(116L));

        var q=query("all");q.setKeyword("封面");
        var version=content(service.page(q)).get(0);
        assertThat(((AttachmentVO)version.get("latestVersion")).getAttachmentId()).isEqualTo(110L);
        assertThat(((AttachmentVO)version.get("formalVersion")).getAttachmentId()).isEqualTo(101L);
        when(access.visibleSqlClause("file","a.attachment_id")).thenReturn("a.attachment_id=110");
        version=content(service.page(q)).get(0);
        assertThat(version).containsEntry("versionCount",1L).containsEntry("formalVersion",null);
    }

    @Test void classificationAndUndoSaveFamilyMetadataWithAnOptimisticRevision() {
        var saved=service.classify(103,new DocumentService.ClassificationEdit("source_photo",0L,false));
        long revision=((Number)saved.get("classificationRevision")).longValue();
        assertThat(saved).containsEntry("usage","source_photo");
        var q=query("photos");q.setOrigin("supplier");q.setAlbumKey("SUP-XX");
        assertThat(content(service.page(q))).anySatisfy(row ->
            assertThat(row).containsEntry("familyId",103L).containsEntry("usage","source_photo").containsEntry("canUndoClassification",true));
        assertThatThrownBy(()->service.classify(103,new DocumentService.ClassificationEdit("testing",0L,false))).hasMessageContaining("已变化");
        assertThatThrownBy(()->service.classify(103,new DocumentService.ClassificationEdit("model_3d",revision,false))).hasMessageContaining("无法归入");
        when(access.actorId()).thenReturn(8L);
        assertThatThrownBy(()->service.classify(103,new DocumentService.ClassificationEdit(null,revision,true))).hasMessageContaining("无法撤销");
        when(access.actorId()).thenReturn(7L);
        assertThat(service.classify(103,new DocumentService.ClassificationEdit(null,revision,true))).containsEntry("usage",null);
        assertThat(content(service.page(query("pending")))).anyMatch(row->row.get("familyId").equals(103L));
        assertThat(jdbc.queryForObject("select file_category from plm_attachment where attachment_id=103",String.class)).isEqualTo("sample_image");
        assertThat(jdbc.queryForList("select actor_id from plm_document_classification order by classification_id",Long.class)).containsExactly(7L,7L);
        doThrow(new BusinessException(40103,"无对象权限")).when(access).requireFile(103);
        assertThatThrownBy(()->service.classify(103,new DocumentService.ClassificationEdit("testing",revision,false))).hasMessageContaining("权限");
    }
}
