"""独立群组 HTTP/SSE 验收。只连接显式指定的测试服务，不连接生产数据库。"""
import argparse
import http.cookiejar
import json
import queue
import threading
import time
import urllib.error
import urllib.request
import uuid


class Client:
    def __init__(self, base):
        self.base = base.rstrip('/')
        self.cookies = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.cookies))

    def request(self, path, method='GET', body=None, expected=200, headers=None, raw=False):
        request_headers = dict(headers or {})
        data = body
        if body is not None and not isinstance(body, bytes):
            data = json.dumps(body, ensure_ascii=False).encode('utf-8')
            request_headers['Content-Type'] = 'application/json'
        req = urllib.request.Request(self.base + '/' + path, data=data, method=method, headers=request_headers)
        try:
            response = self.opener.open(req, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        content = response.read()
        if raw:
            return response, content
        result = json.loads(content)
        assert result['code'] == expected, (method, path, result)
        return result.get('data')

    def register(self, username, name):
        user = self.request('auth/register', 'POST', {'username': username, 'displayName': name, 'password': 'group-test-password-123'})
        assert 'passwordHash' not in user
        return user

    def send(self, group_id, text, mention=False, request_id=None):
        return self.request(f'groups/{group_id}/messages', 'POST', {'content': text, 'mentionsBot': mention, 'clientRequestId': request_id or str(uuid.uuid4())})

    def task(self, task_id):
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            result = self.request(f'group-tasks/{task_id}')
            if result['status'] in ('COMPLETED', 'FAILED'):
                assert result['status'] == 'COMPLETED', result
                return result
            time.sleep(0.2)
        raise AssertionError('AI task did not complete')

    def upload(self, group_id, name, content, file_id=None):
        boundary = '----GroupSmoke' + uuid.uuid4().hex
        body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
                'Content-Type: text/plain\r\n\r\n').encode() + content.encode() + f'\r\n--{boundary}--\r\n'.encode()
        path = f'groups/{group_id}/files' + (f'/{file_id}' if file_id else '')
        return self.request(path, 'PUT' if file_id else 'POST', body, headers={'Content-Type': 'multipart/form-data; boundary=' + boundary})

    def file_ready(self, group_id, file_id):
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            item = next(item for item in self.request(f'groups/{group_id}/files') if item['id'] == file_id)
            assert item['status'] != 'FAILED', item
            if item['status'] == 'READY':
                return item
            time.sleep(0.2)
        raise AssertionError('File not indexed')


def main(base):
    run = uuid.uuid4().hex[:8]
    owner, member, outsider = Client(base), Client(base), Client(base)
    alice = owner.register('alice_' + run, '林川')
    bob = member.register('bob_' + run, '陈语')
    outsider.register('eve_' + run, '另一个群成员')
    group = owner.request('groups', 'POST', {'name': '产品研发讨论组'})
    group_id = group['id']
    member.request('groups/join', 'POST', {'inviteCode': group['inviteCode']})
    other = outsider.request('groups', 'POST', {'name': '财务资料群'})
    outsider.request(f'groups/{group_id}/messages', expected=40101)
    outsider.request(f'groups/{group_id}/members', expected=40101)
    owner.request(f'groups/{group_id}/messages', 'POST', {'content': '跨站请求', 'clientRequestId': 'csrf', 'mentionsBot': False}, expected=40101, headers={'Origin': 'https://untrusted.invalid'})
    print('PASS authenticated identities, membership isolation and CSRF checks', flush=True)

    events = queue.Queue()
    def listen():
        try:
            response = member.opener.open(base.rstrip('/') + f'/groups/{group_id}/events', timeout=20)
            event, data = '', []
            for raw in response:
                line = raw.decode().rstrip('\r\n')
                if not line:
                    if data:
                        events.put((event, json.loads('\n'.join(data))))
                    event, data = '', []
                elif line.startswith('event:'):
                    event = line[6:].strip()
                elif line.startswith('data:'):
                    data.append(line[5:].lstrip())
        except Exception as error:
            events.put(('stream-error', type(error).__name__))

    threading.Thread(target=listen, daemon=True).start()
    event, _ = events.get(timeout=15)
    assert event == 'ready', event
    first = owner.send(group_id, '确定周五进行联调，服务使用 10010 端口。', request_id='first-' + run)['message']
    event, data = events.get(timeout=10)
    assert event == 'message.created' and data['id'] == first['id'], (event, data)
    retry = owner.send(group_id, first['content'], request_id='first-' + run)['message']
    assert retry['id'] == first['id']
    source = member.send(group_id, '我负责整理部署文档，截止时间待确认。')['message']
    owner.send(group_id, '上线时间仍有分歧，等待周四评审后确认。')
    detail = member.request(f'groups/{group_id}')
    assert detail['unreadCount'] == 2, detail
    print('PASS realtime SSE delivery, message idempotency and per-user unread count', flush=True)

    cutoff = detail['nextSeq']
    summary_task = member.request(f'groups/{group_id}/summary', 'POST', {'fromSeq': 0, 'toSeq': cutoff})
    owner.send(group_id, '这是摘要发起之后的新消息，不能混入上一个摘要。')
    summary = member.task(summary_task['id'])
    owner.request(f"group-tasks/{summary['id']}", expected=40101)
    summary_data = json.loads(summary['result'])
    assert summary_data['toSeq'] == cutoff
    assert all(item['seq'] <= cutoff for item in summary_data['sources'])
    assert member.request(f'groups/{group_id}')['lastReadSeq'] == 0
    member.request(f'groups/{group_id}/read', 'POST', {'seq': cutoff})
    assert member.request(f'groups/{group_id}')['unreadCount'] == 1
    print('PASS frozen summary range, private results and explicit read cursor', flush=True)

    extraction = member.request(f'groups/{group_id}/todo-drafts', 'POST', {'fromSeq': 0, 'toSeq': cutoff})
    drafts = json.loads(member.task(extraction['id'])['result'])['drafts']
    assert drafts and source['id'] in drafts[0]['sourceMessageIds'], drafts
    assert owner.request(f'groups/{group_id}/todos') == []
    confirmed = member.request(f'groups/{group_id}/todos/confirm', 'POST', {'taskId': extraction['id'], 'drafts': drafts})
    duplicate = member.request(f'groups/{group_id}/todos/confirm', 'POST', {'taskId': extraction['id'], 'drafts': drafts})
    assert confirmed[0]['id'] == duplicate[0]['id']
    owner.request(f"groups/{group_id}/todos/{confirmed[0]['id']}", 'PATCH', {'status': 'IN_PROGRESS'})
    print('PASS todo extraction drafts, explicit confirmation, duplicate prevention and editing', flush=True)

    file = owner.upload(group_id, '部署指南.md', '# 部署指南\n先启动数据库，再启动服务。服务端口为 10010。')
    owner.file_ready(group_id, file['id'])
    assert 'storageName' not in file
    outsider.request(f'groups/{group_id}/files', expected=40101)
    outsider.request(f'groups/{group_id}/files/search?query=test', expected=40101)
    outsider.request(f"groups/{group_id}/files/{file['id']}/download", expected=40101)
    assert outsider.request(f"groups/{other['id']}/files/search?query=test") == []
    sources = member.request(f'groups/{group_id}/files/search?query=test')
    assert sources and sources[0]['id'] == file['id'], sources
    _, content = member.request(f"groups/{group_id}/files/{file['id']}/download", raw=True)
    assert '10010' in content.decode()
    bot = member.send(group_id, '@千言 群文件中的部署顺序是什么？', mention=True)
    member.task(bot['task']['id'])
    bot_messages = owner.request(f'groups/{group_id}/messages?afterSeq=0&limit=100')
    reply = next(item for item in bot_messages if item['senderType'] == 'BOT')
    assert reply['sources'] and reply['sources'][0]['id'] == file['id'], reply
    print('PASS real PgVector search, protected downloads and cited bot file answers', flush=True)

    owner.upload(group_id, '部署指南.md', '# 新版\n服务已改用 10012 端口。', file_id=file['id'])
    updated = owner.file_ready(group_id, file['id'])
    assert updated['version'] == 2
    sources = member.request(f'groups/{group_id}/files/search?query=test')
    assert all(item['version'] == 2 and '10012' in item['excerpt'] for item in sources), sources
    owner.request(f"groups/{group_id}/files/{file['id']}", 'DELETE')
    assert member.request(f'groups/{group_id}/files/search?query=test') == []
    member.request(f"groups/{group_id}/files/{file['id']}/download", expected=40400)
    print('PASS file version replacement and immediate delete invalidation', flush=True)

    owner.request(f"groups/{group_id}/members/{bob['id']}", 'DELETE')
    member.request(f'groups/{group_id}/messages', expected=40101)
    owner.request('auth/logout', 'POST')
    owner.request('auth/me', expected=40100)
    print('PASS removal revokes group access and logout revokes session', flush=True)
    print(json.dumps({'testGroupId': group_id, 'owner': alice['username'], 'member': bob['username'], 'result': 'all checks passed'}, ensure_ascii=False), flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--base', default='http://localhost:10011/api')
    args = parser.parse_args()
    main(args.base)
