package com.yuewei.plm.module.process.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.module.process.dto.*;
import com.yuewei.plm.module.process.vo.*;
import java.util.*;
import java.util.stream.Collectors;
import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.*;

public final class RouteTemplateSnapshot {
    private RouteTemplateSnapshot() {}
    private static final Set<String> OPERATION_IDENTITY_FIELDS = Set.of(
        "productSpecificCode", "phoneModelCode", "colorCode", "businessOperationCode",
        "businessOperationCodeManualFlag", "generatedFinishedProductCode", "codeGenerationContext"
    );
    public static ProcessRouteSaveDTO copy(ProcessRouteVO source,ObjectMapper json) {
        return copy(source,json,false);
    }

    @SuppressWarnings("unchecked")
    public static ProcessRouteSaveDTO copy(ProcessRouteVO source,ObjectMapper json, boolean common) {
        var sourceOperations=source.getOperations();
        var nodeCodes = sourceOperations.stream().collect(Collectors.toMap(ProcessOperationVO::getProcessId, op -> common ? "N"+op.getSequenceNo() : op.getNodeCode()));
        var graphEdges = source.getGraph()==null ? List.<Map<String,Object>>of() : (List<Map<String, Object>>) source.getGraph().get("edges");
        var dto = new ProcessRouteSaveDTO();
        dto.setProcessName(source.getProcessName());
        dto.setOperations(sourceOperations.stream().map(op -> {
            var copy=operation(op,json);
            if(common) {
                copy.setNodeCode(nodeCodes.get(op.getProcessId())); copy.setLocalNodeCode(copy.getNodeCode());
                copy.setOperationMasterProcessId(null);
                // Only reusable process settings travel across product scopes.
                try {
                    var params=json.readTree(Objects.requireNonNullElse(copy.getProcessParamJson(),"{}"));
                    removeScope(params);
                    copy.setProcessParamJson(params.toString());
                } catch(com.fasterxml.jackson.core.JsonProcessingException e) { throw invalid("模板节点配置 JSON 无效"); }
                copy.setRemark(null);
            }
            return copy;
        }).toList());
        dto.setEdges(graphEdges.stream().map(edge -> new ProcessRouteSaveDTO.Edge(
            nodeCodes.get(((Number) edge.get("fromNodeId")).longValue()),
            nodeCodes.get(((Number) edge.get("toNodeId")).longValue()),
            (Integer) edge.get("edgeNo"), (String) edge.get("relationType"), (String) edge.get("label"),
            edge.get("condition") == null ? null : json.valueToTree(edge.get("condition"))
        )).toList());
        if(common) for(var edge:dto.getEdges()) {
            if(edge.condition()!=null) {
                var generic=edge.condition().deepCopy();
                removeScope(generic);
                require(generic.equals(edge.condition()),"连接条件含产品或款号范围，不能另存为通用模板");
            }
        }
        if (common && source.getGraph()==null) {
            var edges=new ArrayList<ProcessRouteSaveDTO.Edge>();
            for (int i=1;i<dto.getOperations().size();i++) edges.add(new ProcessRouteSaveDTO.Edge(
                dto.getOperations().get(i-1).getNodeCode(),dto.getOperations().get(i).getNodeCode(),i,"sequence",null,null));
            dto.setEdges(edges);
        }
        return dto;
    }

    private static final Set<String> SCOPED_KEYS=Set.of("productid","productcode","productspecificcode","phonemodelcode","modelcode",
        "colorcode","articlecodes","articlecode","skucode","skuid","businessoperationcode","businessoperationcodemanualflag",
        "generatedfinishedproductcode","codegenerationcontext","nodecode","localnodecode","sourceroutecode","sourceprocessid");
    private static void removeScope(com.fasterxml.jackson.databind.JsonNode node) {
        if(node instanceof ObjectNode object) {
            var names=new ArrayList<String>();object.fieldNames().forEachRemaining(names::add);
            for(var name:names) {
                if(SCOPED_KEYS.contains(name.replace("_","").toLowerCase(Locale.ROOT))) object.remove(name);
                else removeScope(object.get(name));
            }
        } else if(node.isArray()) node.forEach(RouteTemplateSnapshot::removeScope);
    }

    private static ProcessOperationDTO operation(ProcessOperationVO source,ObjectMapper json) {
        var dto = new ProcessOperationDTO();
        dto.setNodeCode(source.getNodeCode());
        dto.setLocalNodeCode(source.getLocalNodeCode());
        dto.setSequenceNo(source.getSequenceNo());
        dto.setPositionX(source.getPositionX());
        dto.setPositionY(source.getPositionY());
        dto.setOperationMasterProcessId(source.getOperationMasterProcessId());
        dto.setOperationCode(source.getOperationCode());
        dto.setProcessName(source.getProcessName());
        dto.setStandardTimeMins(source.getStandardTimeMins());
        dto.setQualityRequirement(source.getQualityRequirement());
        dto.setRemark(source.getRemark());
        if (source.getProcessParamJson() != null) {
            try {
                var config = json.readTree(source.getProcessParamJson());
                require(config instanceof ObjectNode, "模板节点配置须为 JSON 对象");
                ((ObjectNode) config).remove(OPERATION_IDENTITY_FIELDS);
                dto.setProcessParamJson(config.toString());
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                throw invalid("模板节点配置 JSON 无效");
            }
        }
        return dto;
    }
}
