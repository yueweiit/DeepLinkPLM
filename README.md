# DeepLinkPLM

面向手机配件业务的产品研发与供应商协作系统。使用 Vue 3 / TypeScript、Spring Boot / Java 17 和 PostgreSQL，保留 Python 手机市场资料采集子服务。

包含新品研发、开模申请、模具排程、BOM与工艺、供应商产品目录、样品选择与收样借还，以及销售订单与模具成本统计。手机型号与产品主数据统一复用，编码规则见 `coding-rules.md`。

部署、本机联调、CRM 接口和业务验收记录见[项目文档目录](docs/README.md)。

## 源码布局

- `plm-web/`：Vue前端、页面和组件测试。
- `plm-server/`：Spring Boot接口、领域服务、Flyway迁移与测试。
- `services/phone-watch/`：Python采集及内部API。
- `services/dingtalk-mold-sync/`：钉钉连接器适配代码。
- `scripts/`：主数据导出、维护及本地验收工具。

## 构建

后端使用 Java 17 和 Maven。公司生产构建前，按[私有迁移恢复说明](docs/private-migration-resources.md)从私有发布 JAR 恢复清单中的历史迁移。公开仓库保存文件名和校验值。

```sh
mvn -f plm-server/pom.xml package -DskipTests
```

前端使用 Node.js 和仓库锁定的依赖：

```sh
cd plm-web
npm ci
npm run type-check
npm run test:run
npm run build
```

本地编排见 `docker-compose.yml`；各环境通过环境变量提供自己的数据库、文件目录和集成配置。Python依赖位于 `services/phone-watch/requirements.txt`，配置样例见该目录 `.env.example`。

真实钉钉写入、中央编码和外部派发使用各自的显式开关；开发与测试应使用本地数据库和模拟外部边界。

## 本机内网访问

以下步骤用于本机 Docker 联调。生产环境使用服务器自己的 Compose 和 `.env`。[生产部署说明](docs/production-deploy.md)

首次启用内网访问时，启动 Docker Desktop，在项目根目录打开 PowerShell 并运行以下命令。

```powershell
.\docs\local-testing\start-plm-lan.ps1
```

脚本会将 `docs/local-testing/docker-compose.lan.yml` 叠加到原有 Compose 配置上。它自动识别内网 IPv4，把 IP 临时传给 Compose，并在终端显示 PLM 网页和 CRM 接口地址。

服务在运行时，直接访问脚本输出的地址。换网导致 IP 变化，或需要重新启动本机内网入口时，再运行一次脚本。

需要指定网卡地址时，可传入 `-LanIp 192.168.1.10`。`PLM_LAN_PORT` 默认取 `WEB_PORT`，`WEB_PORT` 默认是 `8111`。直接使用 Compose 时，在 `.env.local` 设置 `PLM_LAN_IP`，用 `--env-file .env.local` 加载该文件，并在原有的 `-f` 参数之后、`up` 之前加上 `-f docs/local-testing/docker-compose.lan.yml`。

PLM 页面与 API 共用同一个内网入口。CRM 的基础地址在该入口后加 `/api/integrations/v3/crm`。

本机的 CRM 参数统一放在私有 `.env.local` 中。使用这份本机覆盖文件启动 `server` 时，Compose 将 `PLM_INTEGRATIONS_CRM_OPENAPI_*` 传给 PLM 后端，用于设置开关、服务账号 ID、Token 摘要和签名密钥。CRM 后端使用其中的 `PLM_BASE_URL` 和 `PLM_API_TOKEN`，调用时带 `Authorization: Bearer <Token>`。

已有后端运行时，启动脚本会更新网页容器的内网绑定。修改 CRM 服务端参数后，使用相同的 Compose 文件重新创建本机 `server`。

## 发布来源

本仓库从已冻结和验收的源码建立，未复制旧Git历史。发布源码清单与验证结果见[发布源码与验证记录](docs/releases/release-source.md)。生产凭证、数据库备份、业务Excel/PDF、运行图片与附件、日志和缓存均不在仓库中。
