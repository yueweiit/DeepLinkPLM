import io
import json
import importlib.util
from pathlib import Path
from urllib.parse import urlsplit
import unittest

spec = importlib.util.spec_from_file_location('central', Path(__file__).resolve().parents[1] / 'central_mold_codes.py')
central = importlib.util.module_from_spec(spec)
spec.loader.exec_module(central)


class CentralCodeTests(unittest.TestCase):
    def client(self, response, seen=None):
        def open(request, timeout):
            path = urlsplit(request.full_url).path
            if path.endswith('/phone-models/resolve'):
                result = {'status': 'ready', 'phoneModelId': 18, 'phoneModelCode': '1218',
                          'canonicalName': 'Apple iPhone 18 Pro', 'created': False, 'reason': ''}
            elif path.endswith('/phone-model-groups/resolve'):
                result = {'status': 'missing', 'members': [], 'reason': 'No registered group'}
            else:
                result = response
            if seen is not None:
                seen.append((path, json.loads(request.data)))
            return io.BytesIO(json.dumps({'code': 0, 'data': result}).encode())
        return central.CentralMoldCodes('https://plm.example/api/v1/integrations/dingtalk/mold-code-reservations', lambda: 'test-token', open)

    def response(self, status='reuse'):
        return {'resolutionStatus': status, 'businessPhone': {'phoneModelId': 18, 'phoneModelCode': '1218'},
                'moldPhoneCode': '1145', 'manufacturingPhoneCode': '1145', 'manufacturingProductId': 100,
                'materialResolutionStatus': 'ready', 'relationId': 7, 'relationVersion': 3,
                'generatedCodes': 'MBA101145 / MBA201145',
                'moldCodes': [{'code': 'MBA101145'}, {'code': 'MBA201145'}]}

    def reserve(self, client, **changes):
        args = dict(intent='reuse', product_line_id=55, phone_model_id=18, hole_type='large', relation_id=7, relation_version=3)
        args.update(changes)
        return client.reserve('same-id-12345', '亮甲', 'Apple iPhone 18 Pro Max', **args)

    def test_legacy_output_retains_original_mold_segment_and_stable_request_without_rewriting_business_phone(self):
        seen = []
        result = self.reserve(self.client(self.response(), seen))
        self.assertEqual(result['phone_code'], '1145')
        self.assertEqual(result['business_phone_code'], '1218')
        self.assertEqual(result['mold_codes'], ['MBA101145', 'MBA201145'])
        self.assertEqual(seen[-1][1], {'requestId': 'same-id-12345', 'tipo': '亮甲', 'model': 'Apple iPhone 18 Pro Max',
                                  'intent': 'reuse', 'productLineId': 55, 'phoneModelId': 18, 'holeType': 'large',
                                  'structureDescription': '', 'relationId': 7, 'relationVersion': 3})
        self.assertEqual(seen[0][0], '/api/v1/integrations/dingtalk/phone-models/resolve')
        self.assertEqual(seen[-1][0], '/api/v1/integrations/dingtalk/mold-code-reservations')

    def test_errors_never_fall_back_to_sql_allocation(self):
        def fail(*args, **kwargs):
            raise OSError('transport detail must not be exposed')
        client = central.CentralMoldCodes('https://plm.example/api/v1/integrations/dingtalk/mold-code-reservations', lambda: 'test', fail)
        with self.assertRaisesRegex(RuntimeError, 'same request ID'):
            self.reserve(client)

    def test_untrusted_plain_http_and_credentials_in_urls_are_rejected(self):
        for url in ['http://example.com/api/v1/integrations/dingtalk/mold-code-reservations',
                    'https://user:secret@example.com/api/v1/integrations/dingtalk/mold-code-reservations',
                    'https://example.com/api/v1/integrations/dingtalk/mold-code-reservations?token=secret']:
            with self.assertRaises(ValueError):
                central.CentralMoldCodes(url, lambda: 'test')

    def test_unknown_or_old_unqualified_requests_stop_before_transport(self):
        seen = []
        client = self.client(self.response(), seen)
        with self.assertRaisesRegex(ValueError, 'explicitly'):
            client.reserve('old-id', '亮甲', 'iPhone 18 Pro Max')
        with self.assertRaisesRegex(ValueError, 'explicitly'):
            self.reserve(client, intent='pending')
        self.assertEqual(seen, [])

    def test_mold_only_result_never_pretends_to_authorize_a_manufacturing_material(self):
        response = self.response()
        response.update(manufacturingPhoneCode=None, manufacturingProductId=None, materialResolutionStatus='pending')
        result = self.reserve(self.client(response))
        self.assertEqual(result['mold_phone_code'], '1145')
        self.assertIsNone(result['manufacturing_phone_code'])
        self.assertEqual(result['material_resolution_status'], 'pending')

    def test_scope_or_relation_version_change_does_not_silently_accept_other_codes(self):
        response = self.response()
        response['relationVersion'] = 4
        with self.assertRaisesRegex(RuntimeError, 'same request ID'):
            self.reserve(self.client(response))
        response = self.response()
        response['businessPhone']['phoneModelId'] = 17
        with self.assertRaises(RuntimeError):
            self.reserve(self.client(response))

    def test_explicit_new_precision_request_has_no_reuse_relation(self):
        seen = []
        response = self.response('new')
        response.update(moldPhoneCode='1218', manufacturingPhoneCode='1218', relationId=None, relationVersion=None)
        result = self.reserve(self.client(response, seen), intent='new', hole_type='precision', relation_id=None, relation_version=None)
        self.assertEqual(result['phone_code'], '1218')
        reservation = next(body for path, body in seen if path.endswith('/mold-code-reservations'))
        self.assertNotIn('relationId', reservation)

    def test_mixed_hole_aliases_are_sent_as_the_v2_mixed_value(self):
        seen = []
        client = self.client(self.response('new'), seen)

        client.reserve('mixed-request', '亮甲', 'iPhone 18 Pro', intent='new',
                       product_line_id=55, phone_model_id=18, hole_type='H')

        reservation = next(body for path, body in seen if path.endswith('/mold-code-reservations'))
        self.assertEqual(reservation['holeType'], 'mixed')
        with self.assertRaises(ValueError):
            client.reserve('other-request', '亮甲', 'iPhone 18 Pro', intent='new',
                           product_line_id=55, phone_model_id=18, hole_type='other')
        self.assertEqual(sum(path.endswith('/mold-code-reservations') for path, _ in seen), 1)

    def test_registered_combination_resolves_to_its_explicit_mold_code_base(self):
        seen = []
        response = self.response('new')
        response['businessPhone'] = {'phoneModelId': 17, 'phoneModelCode': '1144'}
        response['moldPhoneCode'] = '1144'
        response['generatedCodes'] = 'MBA10D1144 / MBA20D1144'
        response['moldCodes'] = [{'code': 'MBA10D1144'}, {'code': 'MBA20D1144'}]

        def open(request, timeout):
            path = urlsplit(request.full_url).path
            body = json.loads(request.data)
            seen.append((path, body))
            if path.endswith('/phone-models/resolve'):
                data = {'status': 'missing', 'phoneModelId': 0, 'phoneModelCode': '',
                        'canonicalName': body['modelName'], 'created': False,
                        'reason': '组合型号须先在 PLM 登记明确的手机成员关系'}
            elif path.endswith('/phone-model-groups/resolve'):
                data = {'status': 'ready', 'productLineId': 55, 'modelName': body['modelName'],
                        'phoneModelId': 17, 'phoneModelCode': '1144', 'codeItemId': 170,
                        'moldCodeBasePhoneModelId': 17, 'moldCodeBasePhoneModelCode': '1144',
                        'phoneModelIds': [17, 18], 'phoneModelCodes': ['1144', '1145'],
                        'members': [{'phoneModelId': 17, 'phoneModelCode': '1144'},
                                    {'phoneModelId': 18, 'phoneModelCode': '1145'}]}
            else:
                data = response
            return io.BytesIO(json.dumps({'code': 0, 'data': data}).encode())

        client = central.CentralMoldCodes(
            'https://plm.example/api/v1/integrations/dingtalk/mold-code-reservations',
            lambda: 'test-token', open)
        result = client.reserve('combination-approval', '亮甲', 'IP 17 Pro / 18 Pro', intent='new',
                                product_line_id=55, phone_model_id=18, hole_type='large',
                                expected_phone_code='1145', is_new_model=True)

        self.assertEqual(result['mold_codes'], ['MBA10D1144', 'MBA20D1144'])
        self.assertEqual(seen[1][1]['modelName'], 'IP 17 Pro / 18 Pro')
        self.assertEqual(seen[1][1]['productLineId'], 55)
        self.assertEqual(seen[2][1]['phoneModelId'], 17)
        self.assertEqual(seen[2][1]['phoneCodeItemId'], 170)

    def test_combination_marking_is_resolved_separately_after_a_unique_phone_match(self):
        seen = []
        response = self.response('new')
        response['businessPhone'] = {'phoneModelId': 17, 'phoneModelCode': '1144'}
        response['moldPhoneCode'] = '1144'
        response['generatedCodes'] = 'MBA10D1144 / MBA20D1144'
        response['moldCodes'] = [{'code': 'MBA10D1144'}, {'code': 'MBA20D1144'}]

        def open(request, timeout):
            path = urlsplit(request.full_url).path
            body = json.loads(request.data)
            seen.append((path, body))
            if path.endswith('/phone-models/resolve'):
                data = {'status': 'ready', 'phoneModelId': 17, 'phoneModelCode': '1144',
                        'canonicalName': 'iPhone 17 Pro', 'created': False, 'reason': ''}
            elif path.endswith('/phone-model-groups/resolve'):
                data = {'status': 'ready', 'productLineId': 55, 'modelName': body['modelName'],
                        'phoneModelId': 17, 'phoneModelCode': '1144', 'codeItemId': 170,
                        'moldCodeBasePhoneModelId': 17, 'moldCodeBasePhoneModelCode': '1144',
                        'members': [{'phoneModelId': 17, 'phoneModelCode': '1144'},
                                    {'phoneModelId': 18, 'phoneModelCode': '1145'}]}
            else:
                data = response
            return io.BytesIO(json.dumps({'code': 0, 'data': data}).encode())

        client = central.CentralMoldCodes(
            'https://plm.example/api/v1/integrations/dingtalk/mold-code-reservations',
            lambda: 'test-token', open)
        result = client.reserve('combination-marking', '亮甲', 'iPhone 17 Pro', intent='new',
                                product_line_id=55, phone_model_id=17, hole_type='large',
                                combination_marking='IP 17 PRO / 18 PRO')

        self.assertEqual(result['mold_codes'], ['MBA10D1144', 'MBA20D1144'])
        self.assertEqual(seen[1][1]['modelName'], 'IP 17 PRO / 18 PRO')
        self.assertEqual(seen[2][1]['phoneModelId'], 17)

    def test_unique_phone_match_conflicting_with_registered_combination_stops_reservation(self):
        seen = []

        def open(request, timeout):
            path = urlsplit(request.full_url).path
            body = json.loads(request.data)
            seen.append((path, body))
            if path.endswith('/phone-models/resolve'):
                data = {'status': 'ready', 'phoneModelId': 19, 'phoneModelCode': '1199',
                        'canonicalName': 'iPhone 17 Pro', 'created': False, 'reason': ''}
            elif path.endswith('/phone-model-groups/resolve'):
                data = {'status': 'ready', 'productLineId': 55, 'modelName': body['modelName'],
                        'phoneModelId': 17, 'phoneModelCode': '1144',
                        'moldCodeBasePhoneModelId': 17, 'moldCodeBasePhoneModelCode': '1144',
                        'members': [{'phoneModelId': 17, 'phoneModelCode': '1144'},
                                    {'phoneModelId': 18, 'phoneModelCode': '1145'}]}
            else:
                data = self.response('new')
            return io.BytesIO(json.dumps({'code': 0, 'data': data}).encode())

        client = central.CentralMoldCodes(
            'https://plm.example/api/v1/integrations/dingtalk/mold-code-reservations',
            lambda: 'test-token', open)
        with self.assertRaisesRegex(RuntimeError, 'identity not resolved'):
            client.reserve('wrong-combination-member', '亮甲', 'iPhone 17 Pro', intent='new',
                           product_line_id=55, phone_model_id=19, hole_type='large',
                           combination_marking='IP 17 PRO / 18 PRO')
        self.assertFalse(any(path.endswith('/mold-code-reservations') for path, _ in seen))

    def test_missing_combination_stops_before_mold_reservation(self):
        seen = []
        def open(request, timeout):
            path = urlsplit(request.full_url).path
            seen.append((path, json.loads(request.data)))
            if path.endswith('/phone-models/resolve'):
                data = {'status': 'missing', 'reason': 'not registered'}
            elif path.endswith('/phone-model-groups/resolve'):
                data = {'status': 'missing', 'reason': 'not registered'}
            else:
                data = self.response('new')
            return io.BytesIO(json.dumps({'code': 0, 'data': data}).encode())

        client = central.CentralMoldCodes(
            'https://plm.example/api/v1/integrations/dingtalk/mold-code-reservations',
            lambda: 'test-token', open)
        with self.assertRaisesRegex(RuntimeError, 'identity not resolved'):
            client.reserve('unknown-combination', '亮甲', 'IP 17 Pro / 18 Pro', intent='new',
                           product_line_id=55, phone_model_id=18, hole_type='large')
        self.assertFalse(any(path.endswith('/mold-code-reservations') for path, _ in seen))

    def test_ambiguous_direct_name_uses_group_only_when_registered_members_match(self):
        seen = []
        direct = {'status': 'conflict', 'phoneModelIds': [17, 18],
                  'reason': '手机型号名称关联了多个 PLM 标准身份，请在 PLM 核对'}
        group = {'status': 'ready', 'phoneModelId': 17, 'phoneModelCode': '1144',
                 'moldCodeBasePhoneModelId': 17, 'moldCodeBasePhoneModelCode': '1144',
                 'members': [{'phoneModelId': 17, 'phoneModelCode': '1144'},
                             {'phoneModelId': 18, 'phoneModelCode': '1145'}]}

        def open(request, timeout):
            path = urlsplit(request.full_url).path
            seen.append(path)
            data = direct if path.endswith('/phone-models/resolve') else group
            return io.BytesIO(json.dumps({'code': 0, 'data': data}).encode())

        client = central.CentralMoldCodes(
            'https://plm.example/api/v1/integrations/dingtalk/mold-code-reservations',
            lambda: 'test-token', open)
        result = client.resolve_phone_identity('combined-model', 'IP 17 Pro / 18 Pro', 55)

        self.assertEqual(result['moldCodeBasePhoneModelId'], 17)
        self.assertEqual(seen, ['/api/v1/integrations/dingtalk/phone-models/resolve',
                                '/api/v1/integrations/dingtalk/phone-model-groups/resolve'])

    def test_ambiguous_direct_name_does_not_use_a_different_registered_group(self):
        seen = []
        direct = {'status': 'conflict', 'phoneModelIds': [17, 19],
                  'reason': '手机型号名称关联了多个 PLM 标准身份，请在 PLM 核对'}
        group = {'status': 'ready', 'phoneModelId': 17, 'phoneModelCode': '1144',
                 'moldCodeBasePhoneModelId': 17, 'moldCodeBasePhoneModelCode': '1144',
                 'members': [{'phoneModelId': 17, 'phoneModelCode': '1144'},
                             {'phoneModelId': 18, 'phoneModelCode': '1145'}]}

        def open(request, timeout):
            path = urlsplit(request.full_url).path
            seen.append(path)
            data = direct if path.endswith('/phone-models/resolve') else group
            return io.BytesIO(json.dumps({'code': 0, 'data': data}).encode())

        client = central.CentralMoldCodes(
            'https://plm.example/api/v1/integrations/dingtalk/mold-code-reservations',
            lambda: 'test-token', open)
        result = client.resolve_phone_identity('combined-model', 'IP 17 Pro / 18 Pro', 55)

        self.assertEqual(result, direct)
        self.assertEqual(len(seen), 2)


if __name__ == '__main__':
    unittest.main()
