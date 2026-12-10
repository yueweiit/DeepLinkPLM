# 项目文档

## 部署与本机测试

- [生产部署、预检和回滚](production-deploy.md)
- [本机 Docker 内网访问与 CRM 联调](../README.md#本机内网访问)
- [私有历史迁移恢复](private-migration-resources.md)

## CRM 对接

- [实物排程与手机型号接口 v3.1](crm/PLM-CRM-实物排程与手机型号最终接口文档-v3.0.md)
- [实施与测试报告](crm/PLM-CRM-实物排程与手机型号实施与测试报告-v3.0.md)
- [原始代码改造方案](crm/PLM-CRM-实物排程与手机型号代码改造方案-v3.0.md)

排查既有开模排程出站推送时，可用 `/api/v1/integrations/crm/mold-schedules` 管理接口查询状态和补发。旧版报文与签名约定见 [v1.0 历史契约](https://github.com/yueweiit/DeepLinkPLM/blob/b69b6ad33d793a4442f7c231cc13c8f948138c8e/docs/PLM-CRM-%E5%BC%80%E6%A8%A1%E6%97%B6%E9%97%B4%E7%AE%A1%E6%8E%A7%E6%9C%80%E7%BB%88%E6%8E%A5%E5%8F%A3%E6%96%87%E6%A1%A3-v1.0.md)。

## ERP 主数据同步

在「系统管理 → 系统对接 → ERP 主数据同步」办理。先关联已有 ERP 分组，或指定 ERP 上级组后新建。物料可按库存档案、已发布成品、已确认工序和颜色生成的半成品、正式模具编码预览。每批最多提交 10 条物料。任务回执保留原编码、ERP 主键和提交人。已有同码物料通过字段核对后关联，分组改名或换父组单独预览提交。

ERP 建档结果不明时，先在原任务使用「核对结果」读回。确认 ERP 确实未建档后，可在原任务「确认后重发」。ERP 启用自动编号时，核对范围包括可能生成的 ERP 编码。

通过部署编排把以下变量传给 PLM 后端的 `server` 容器。地址填 ERP 站点根地址。`PLM_ERP_CATALOG_SYNC_ENABLED` 默认关闭。

```dotenv
PLM_ERP_CATALOG_SYNC_ENABLED=false
PLM_ERP_CATALOG_SYNC_BASE_URL=https://erp.example.com
PLM_ERP_CATALOG_SYNC_API_KEY=
PLM_ERP_CATALOG_SYNC_API_SECRET=
```

启用测试站点前，确认目标版本已部署 C5、C7、C8、C9、C10，同步账号来自该站点，并核对 ERP 的分组和库存单位主键。先用样例确认 C5 保留传入的物料原码，再启用正式站点。同步规格前确认 ERP 已安装 `custom_specifications` 字段。

## 模具与共模

- [系统编码规则](../coding-rules.md)和[实现说明](../coding-rules-system-implementation.md)
- [简化录入与自动匹配方案](mold-sharing/共模映射简化录入与自动匹配方案-20261112.md)和[实现与验收](mold-sharing/共模映射简化录入实现与验收-20261112.md)
- [制造身份连接器与订单契约](mold-sharing/共模制造身份连接器与订单契约.md)
- [台账、开模选择、孔型与已有模具组的早期方案和验收](mold-sharing/history/)

## 发布记录

- [发布源码与验证记录](releases/release-source.md)
- [供应商、选品与样品台账](releases/partner-samples/)
- [新品研发、审批与成本](releases/project-development/)
- [账号登录](releases/case-insensitive-login-20261102.md)
