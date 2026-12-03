# PLM MES 模具编码查询接口 v1

MES 通过此接口全量拉取 PLM 已登记的完整模具编码，也可以按产品和手机型号查询。数据包含产品特定码、模具原码、材质、孔型和已确认的适用机型。接口为只读。

## 接入地址和鉴权

| 项目 | 约定 |
| --- | --- |
| 请求 | `GET /api/integrations/v1/mes/mold-codes` |
| 接入地址 | PLM 按环境提供 `PLM_BASE_URL`。生产环境使用 HTTPS。 |
| 凭证 | PLM 向 MES 发放对应环境的专用 Token |
| 请求头 | `Authorization: Bearer <MES_TOKEN>` 和 `Accept: application/json` |
| 响应 | UTF-8 JSON，`X-Request-Id` 用于定位请求 |

`PLM_BASE_URL` 包含协议、主机和端口。例如生产环境使用 `https://plm.example.com`，同一可信局域网内的本机联调可使用 `http://<PLM_LAN_IP>:8111`。部署并启用接口后，PLM 提供对应环境的实际地址和独立 Token。MES 将两项配置保存在后端，请求时携带 Token。

## 查询参数

所有参数均可省略。同一参数传一次。多个筛选条件同时传入时取交集。

| 参数 | 格式 | 说明 |
| --- | --- | --- |
| `productSpecificCode` | 两位英文字母 | PLM 产品特定码，如亮甲 2.0 的 `BA`。输入大小写均可。 |
| `phoneModelCode` | 四位数字字符串 | 匹配模具码中的基准机型码，或已确认适用的自身机型码。保留前导零，例如 `0185`。 |
| `limit` | 1–200 的整数 | 默认 100。 |
| `after` | 上页的 `nextCursor` | 第一页省略，后续保持产品和机型筛选条件一致。 |

全量首次请求。

```bash
curl -H "Accept: application/json" -H "Authorization: Bearer <MES_TOKEN>" "<PLM_BASE_URL>/api/integrations/v1/mes/mold-codes?limit=100"
```

按亮甲 2.0 和机型 `1122` 查询。

```bash
curl -H "Accept: application/json" -H "Authorization: Bearer <MES_TOKEN>" "<PLM_BASE_URL>/api/integrations/v1/mes/mold-codes?productSpecificCode=BA&phoneModelCode=1122"
```

## 响应示例

以下为示例数据。机型 `1122` 已确认适用基准机型 `1121` 的 TPU 精孔模具。

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "items": [
      {
        "codeKey": "MBA10J1121",
        "moldCode": "MBA10J1121",
        "productSpecificCode": "BA",
        "productId": "305",
        "productCode": "NBA4030",
        "productName": "亮甲 2.0",
        "materialCode": "10",
        "material": "TPU",
        "holeMarker": "J",
        "referencePhoneModelCode": "1121",
        "referencePhoneModels": [
          {
            "phoneModelId": "401",
            "phoneModelCode": "1121",
            "phoneModelName": "示例基准机型"
          }
        ],
        "applicablePhones": [
          {
            "phoneModelId": "402",
            "phoneModelCode": "1122",
            "phoneModelName": "示例适用机型",
            "moldSetId": "501",
            "relationshipType": "ENGINEERING_MAPPING",
            "mappingCode": "MBA10J1122",
            "holeType": "precision",
            "structureDescription": "示例结构"
          }
        ],
        "originalCodes": ["MBA10J1121"],
        "sources": ["PHYSICAL_PART", "PRODUCT_REGISTRY"],
        "associationStatus": "LINKED",
        "reviewReasons": []
      }
    ],
    "hasMore": false,
    "nextCursor": null
  },
  "requestId": "mes-example-001",
  "timestamp": "2026-12-02T10:00:00+08:00"
}
```

## 字段说明

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `codeKey` | 字符串 | 完整模具码的大写查询键。每次分页同一键最多返回一条，可用于 MES 幂等更新。 |
| `moldCode` | 字符串 | 一个已登记的原码。多处登记同一码时依次优先取实物部件、产品模具编码台账、模具档案、已批准申请、来源目录。 |
| `originalCodes` | 字符串数组 | 同一码在 PLM 中登记的各个不同原值，保留原有大小写。 |
| `productSpecificCode` | 字符串 | 完整模具码中的两位产品特定码。 |
| `productId`、`productCode`、`productName` | 字符串或 `null` | 可按产品特定码唯一对应时返回 PLM 产品平台资料。 |
| `materialCode`、`material` | 字符串 | `10` 为 `TPU`，`20` 为 `PC`。未识别的历史材质码保留，`material` 为 `null`。 |
| `holeMarker` | 字符串或 `null` | `D` 为大孔，`J` 为精孔，`H` 为混合。历史九位码此字段为 `null`。 |
| `referencePhoneModelCode` | 字符串 | 原模具码中的四位基准机型码，即使机型主数据待补也有该值。 |
| `referencePhoneModels` | 对象数组 | 当前启用的同码标准机型成员。共用一个四位码的成员分别返回。 |
| `applicablePhones` | 对象数组 | 已确认该部件适配的标准机型和实物套。同一码可关联多个适用机型或实物套。 |
| `sources` | 字符串数组 | 记录原码的来源，可同时有多项。 |
| `associationStatus` | 字符串 | `LINKED` 表示产品和基准机型资料已对应。`NEEDS_REVIEW` 表示关联缺失、冲突、停用或仅有来源记录，原因见 `reviewReasons`。 |
| `reviewReasons` | 字符串数组 | 关联待核对的原因。 |

`referencePhoneModels` 和 `applicablePhones` 中的机型对象均有 `phoneModelId`、`phoneModelCode` 和 `phoneModelName`。适用机型对象另有下列字段。

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `moldSetId` | 字符串 | PLM 已登记的适用实物套 ID。 |
| `relationshipType` | 字符串 | `ENGINEERING_MAPPING` 为有效的工程共模映射。`CONFIRMED_PART_FIT` 为台账上确认的具体部件适配。 |
| `mappingCode` | 字符串或 `null` | 适用机型已登记的模具映射码，例如 `MBA10J1122`。原模具编码用外层 `moldCode`。 |
| `holeType`、`structureDescription` | 字符串或 `null` | 工程映射范围。`holeType` 取 `large`、`precision` 或 `mixed`。部件适配未记录此范围时为 `null`。 |

`sources` 取 `PHYSICAL_PART`（实物部件）、`PRODUCT_REGISTRY`（产品模具编码台账）、`MOLD_ARCHIVE`（模具档案）、`APPROVED_APPLICATION`（已批准开模申请）、`ERP_CATALOG`（ERP 来源目录）、`DINGTALK_CATALOG`（钉钉来源目录）。

| `reviewReasons` 取值 | 含义 |
| --- | --- |
| `PRODUCT_LINK_UNRESOLVED` | 找不到唯一的产品平台。 |
| `PRODUCT_CODE_CONFLICT` | 原码中的产品特定码与已挂接产品的资料冲突。 |
| `PRODUCT_INACTIVE` | 对应产品平台已停用。 |
| `REFERENCE_PHONE_LINK_UNRESOLVED` | 基准码暂无启用的标准机型成员。 |
| `MATERIAL_CODE_CONFLICT` | 材质码未识别或与登记部件类型冲突。 |
| `SOURCE_CATALOG_ONLY` | 完整原码目前仅在来源目录中有记录。 |

## 全量同步和共模

1. 从首请求开始拉取。按 `codeKey` 更新编码资料。
2. `hasMore` 为 `true` 时，将 `nextCursor` 原样传入下一页的 `after`，产品及机型筛选条件保持一致。
3. `hasMore` 为 `false` 时本次拉取完成。无匹配时仍返回 HTTP 200，`items` 为 `[]`，`nextCursor` 为 `null`。

接口按请求时的 PLM 资料分页。完成所有页后方可将本次结果用于全量对账。失败页可按原参数重试。

全量覆盖已登记、符合完整格式的九位历史码和含孔型的十位新版码，包括关联待核对的原码。全量采用现有台账、已批准的申请和来源目录。五位目录前缀可继续在 PLM 来源资料中核对。适用关系以 `applicablePhones` 为准，并精确到材质和实物套。

共模时，同一个原模具码可以匹配多个自身机型。MES 在机型关联上使用 `applicablePhones[].phoneModelCode`，在模具关联上使用外层 `moldCode`。普通成品 SKU 继续以各自的机型码作为库存身份。

## 错误处理

| HTTP 状态 | 响应 `code` | 处理 |
| --- | --- | --- |
| 400 | `40001` | 参数不符合约定。按响应 `message` 检查参数名、格式和重复参数。 |
| 401 | `40101` | 缺少有效 MES 凭证。核对当前环境的 Token 和 Bearer 请求头。 |
| 403 | `40103` | 服务账号权限不符，或请求超出 MES 查询范围。联系 PLM 核对 `requestId`。 |
| 503 | `50301` | MES 接口尚未启用，配置不完整或暂不可用。与 PLM 确认服务状态后重试。 |
| 500 | `50001` | 保留响应或请求头中的请求 ID，供 PLM 排查。 |

## PLM 部署配置

PLM 管理员在「系统管理 → 账号与权限」创建专用账号。选择国内角色，启用全部对象，只保留 `product:view` 和 `collaboration:view` 两项权限，字段职责留空。服务账号保持启用，钉钉身份留空。

| PLM 私有环境变量 | 值 |
| --- | --- |
| `PLM_INTEGRATIONS_MES_OPENAPI_ENABLED` | 参数齐备后设置为 `true`，默认关闭。 |
| `PLM_INTEGRATIONS_MES_OPENAPI_SERVICEUSERID` | MES 服务账号的数字 ID。 |
| `PLM_INTEGRATIONS_MES_OPENAPI_TOKENDIGESTS` | Token 原文的 UTF-8 SHA-256 十六进制摘要，每项 64 个字符。轮换期间可用英文逗号分隔多个摘要。 |

PLM 为每个环境生成一枚高熵随机 Token，例如 32 个随机字节的十六进制表示。生成摘要时使用实际发放的字符，去掉命令输出附带的换行。PLM 服务器保存摘要，通过私有渠道向 MES 后端提供 Token 原文。

本机局域网部署从私有 `.env.local` 读取这三项，由 `docs/local-testing/docker-compose.lan.yml` 传给后端。生产部署将这三项写入服务器的私有 `.env`，并在实际使用的 Compose 文件的 `services.server.environment` 中加入下面的映射。部署新版后端时重建 `server` 容器以加载配置。

```yaml
PLM_INTEGRATIONS_MES_OPENAPI_ENABLED: "${PLM_INTEGRATIONS_MES_OPENAPI_ENABLED:-false}"
PLM_INTEGRATIONS_MES_OPENAPI_SERVICEUSERID: "${PLM_INTEGRATIONS_MES_OPENAPI_SERVICEUSERID:-0}"
PLM_INTEGRATIONS_MES_OPENAPI_TOKENDIGESTS: "${PLM_INTEGRATIONS_MES_OPENAPI_TOKENDIGESTS:-}"
```
