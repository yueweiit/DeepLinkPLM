"""Opt-in PLM mold reservation adapter; never allocate or substitute a phone code locally."""
from __future__ import annotations
import json
from urllib.parse import urlsplit, urlunsplit
from urllib.request import Request, build_opener, HTTPRedirectHandler, ProxyHandler


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class CentralMoldCodes:
    def __init__(self, endpoint, token_provider, opener=None):
        url = urlsplit(endpoint)
        if (url.username or url.password or url.query or url.fragment or
                url.path != '/api/v1/integrations/dingtalk/mold-code-reservations' or
                not (url.scheme == 'https' or (url.scheme == 'http' and url.hostname in {'127.0.0.1', 'localhost', 'plm-server'}))):
            raise ValueError('Central reservation endpoint must be trusted HTTPS or internal PLM')
        self.endpoint, self.token_provider = endpoint, token_provider
        self.open = opener or build_opener(NoRedirect(), ProxyHandler({})).open

    def resolve_phone_model(self, request_id, model_name, *, expected_code=None, is_new_model=False,
                            brand_name=None, network_type=None, factory_name=None):
        body = {'requestId': request_id, 'modelName': model_name,
                'isNewModel': bool(is_new_model)}
        for key, value in (('expectedCode', expected_code), ('brandName', brand_name),
                           ('networkType', network_type), ('factoryName', factory_name)):
            if value is not None:
                body[key] = value
        return self._post('/api/v1/integrations/dingtalk/phone-models/resolve', body)

    def resolve_phone_group(self, product_line_id, marking, *, tipo=None):
        if type(product_line_id) is not int or product_line_id < 1:
            raise ValueError('A PLM product line is required to resolve a phone combination')
        if not isinstance(marking, str) or not marking.strip():
            raise ValueError('The complete approval marking is required')
        body = {'productLineId': product_line_id, 'modelName': marking}
        if tipo is not None:
            body['tipo'] = tipo
        return self._post('/api/v1/integrations/dingtalk/phone-model-groups/resolve', body)

    def resolve_phone_identity(self, request_id, model_name, product_line_id, *, phone_model_id=None,
                               expected_code=None, is_new_model=False, brand_name=None,
                               network_type=None, factory_name=None, tipo=None,
                               combination_marking=None):
        direct = self.resolve_phone_model(
            request_id, model_name, expected_code=expected_code, is_new_model=is_new_model,
            brand_name=brand_name, network_type=network_type, factory_name=factory_name)
        direct_ambiguity = direct.get('status') == 'conflict' and direct.get('reason') in {
            '手机型号名称关联了多个 PLM 标准身份，请在 PLM 核对',
            '手机型号名称关联了多个四位编码，请在 PLM 核对',
        }
        direct_ready = direct.get('status') == 'ready'
        resolved_direct_id = direct.get('phoneModelId')
        if direct_ready:
            if type(resolved_direct_id) is not int or resolved_direct_id < 1:
                raise ValueError('PLM returned an invalid phone identity')
            if phone_model_id is not None and phone_model_id != resolved_direct_id:
                raise ValueError('Selected phone identity differs from PLM')

        marking = combination_marking
        if marking is None and isinstance(model_name, str) and ('/' in model_name or '／' in model_name):
            marking = model_name
        group = None
        if isinstance(marking, str) and marking.strip():
            group = self.resolve_phone_group(product_line_id, marking, tipo=tipo)
        if group is None:
            return direct
        if group.get('status') != 'ready':
            if direct_ready:
                return direct
            if direct.get('status') != 'missing' and not direct_ambiguity:
                return direct
            return direct if direct_ambiguity else group

        members = group.get('members')
        base_id = group.get('moldCodeBasePhoneModelId')
        base_code = group.get('moldCodeBasePhoneModelCode')
        if not isinstance(members, list) or len(members) < 2 or type(base_id) is not int:
            raise ValueError('PLM returned an incomplete phone combination')
        member_ids = {member.get('phoneModelId') for member in members if isinstance(member, dict)}
        member_codes = {member.get('phoneModelCode') for member in members if isinstance(member, dict)}
        if len(member_ids) != len(members) or len(member_codes) != len(members) or base_id not in member_ids:
            raise ValueError('PLM returned conflicting phone combination members')
        if direct_ready and resolved_direct_id not in member_ids:
            return {'status': 'conflict', 'phoneModelId': 0, 'phoneModelCode': '',
                    'canonicalName': direct.get('canonicalName', model_name), 'created': False,
                    'reason': '手机型号解析结果与该产品线已登记的组合成员不一致'}
        if direct_ambiguity:
            direct_ids = direct.get('phoneModelIds')
            if not isinstance(direct_ids, list) or set(direct_ids) != member_ids:
                return direct
        if not isinstance(base_code, str) or len(base_code) != 4 or not base_code.isdigit():
            raise ValueError('PLM returned an invalid mold-code base phone code')
        if expected_code is not None and expected_code not in member_codes:
            raise ValueError('Expected phone code is not a member of the PLM combination')
        if phone_model_id is not None and phone_model_id not in member_ids:
            raise ValueError('Selected phone identity is not a member of the PLM combination')
        return group

    def reserve(self, request_id, tipo, phone_model, *, intent=None, product_line_id=None,
                phone_model_id=None, hole_type=None, structure_description='', relation_id=None,
                relation_version=None, phone_code_item_id=None, expected_phone_code=None,
                is_new_model=False, brand_name=None, network_type=None, factory_name=None,
                combination_marking=None):
        body = self._command(request_id, tipo, phone_model, intent, product_line_id, phone_model_id,
                             hole_type, structure_description, relation_id, relation_version, phone_code_item_id)
        resolved = self.resolve_phone_identity(
            request_id, phone_model, product_line_id, phone_model_id=phone_model_id,
            expected_code=expected_phone_code, is_new_model=is_new_model,
            brand_name=brand_name, network_type=network_type, factory_name=factory_name, tipo=tipo,
            combination_marking=combination_marking)
        if resolved.get('status') != 'ready':
            raise RuntimeError('PLM phone identity not resolved; do not generate locally')
        phone_model_id = resolved.get('phoneModelId')
        if type(phone_model_id) is not int or phone_model_id < 1:
            raise RuntimeError('PLM returned no phone identity; do not generate locally')
        resolved_code = resolved.get('phoneModelCode')
        if expected_phone_code is not None and resolved_code != expected_phone_code:
            members = resolved.get('phoneModelCodes')
            if not isinstance(members, list) or expected_phone_code not in members:
                raise RuntimeError('PLM phone code differs from approval data; do not generate locally')
        body['phoneModelId'] = phone_model_id
        resolved_code_item_id = resolved.get('codeItemId')
        if type(resolved_code_item_id) is int and resolved_code_item_id > 0:
            body['phoneCodeItemId'] = resolved_code_item_id
        try:
            data = self._post(urlsplit(self.endpoint).path, body)
            if data['resolutionStatus'] != intent or data['businessPhone']['phoneModelId'] != phone_model_id:
                raise ValueError('PLM returned another business scope')
            code, molds = data['moldPhoneCode'], data['moldCodes']
            if not isinstance(code, str) or len(code) != 4 or not code.isdigit() or not molds or not data['generatedCodes']:
                raise ValueError('PLM did not return confirmed original mold codes')
            if intent == 'reuse' and (data.get('relationId') != relation_id or data.get('relationVersion') != relation_version):
                raise ValueError('PLM returned another relation version')
            # Legacy phone_code is the M-code segment only; it never authorizes N/SKU generation.
            return {'phone_code': code, 'mold_phone_code': code, 'phone_model': phone_model,
                    'business_phone_code': data['businessPhone'].get('phoneModelCode'),
                    'manufacturing_phone_code': data.get('manufacturingPhoneCode'),
                    'manufacturing_product_id': data.get('manufacturingProductId'),
                    'material_resolution_status': data.get('materialResolutionStatus', 'pending'),
                    'final_full_code': data['generatedCodes'], 'mold_codes': [m['code'] for m in molds],
                    'central': data}
        except Exception:
            raise RuntimeError('Central reservation not confirmed; retry the same request ID, do not allocate locally') from None

    def _post(self, path, body):
        endpoint = urlsplit(self.endpoint)
        url = urlunsplit((endpoint.scheme, endpoint.netloc, path, '', ''))
        token = self.token_provider()
        if not token:
            raise RuntimeError('Central PLM authentication unavailable')
        req = Request(url, data=json.dumps(body, ensure_ascii=False).encode(), method='POST',
                      headers={'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token})
        try:
            with self.open(req, timeout=15) as response:
                result = json.loads(response.read(512000))
            if result.get('code') != 0 or not isinstance(result.get('data'), dict):
                raise ValueError('PLM did not confirm the request')
            return result['data']
        except Exception:
            raise RuntimeError('PLM request not confirmed; retry the same request ID') from None

    @staticmethod
    def _command(request_id, tipo, model, intent, product, phone, hole, structure, relation, version, phone_code):
        if not isinstance(request_id, str) or not request_id.strip():
            raise ValueError('A stable request ID is required')
        if intent not in {'new', 'reuse'}:
            raise ValueError('Engineering intent must explicitly be new or reuse; pending cannot allocate codes')
        if type(product) is not int or product < 1 or type(phone) is not int or phone < 1:
            raise ValueError('Actual PLM product and business phone IDs are required')
        hole_types = {
            'large': 'large', 'd': 'large', '大孔': 'large',
            'precision': 'precision', 'j': 'precision', '精孔': 'precision',
            'mixed': 'mixed', 'h': 'mixed', '混合': 'mixed', '混合孔': 'mixed',
        }
        normalized_hole = hole_types.get(hole.strip().lower()) if isinstance(hole, str) else None
        if normalized_hole is None or not isinstance(structure, str):
            raise ValueError('An explicit large, precision, or mixed hole type is required')
        if intent == 'reuse' and (type(relation) is not int or relation < 1 or type(version) is not int or version < 1):
            raise ValueError('Reuse requires a confirmed relation ID and version')
        if intent == 'new' and (relation is not None or version is not None):
            raise ValueError('New mold intent cannot carry an existing reuse relation')
        body = {'requestId': request_id, 'tipo': tipo, 'model': model, 'intent': intent,
                'productLineId': product, 'phoneModelId': phone, 'holeType': normalized_hole, 'structureDescription': structure}
        if relation is not None:
            body.update(relationId=relation, relationVersion=version)
        if phone_code is not None:
            body['phoneCodeItemId'] = phone_code
        return body
