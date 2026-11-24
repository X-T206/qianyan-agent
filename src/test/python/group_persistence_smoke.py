"""服务重启前后使用同一状态文件验证持久化；只应对独立测试服务运行。"""
import argparse
import json
import time
import uuid
from pathlib import Path

from group_http_smoke import Client


def prepare(base, output):
    client = Client(base)
    username = 'restart_' + uuid.uuid4().hex[:8]
    user = client.register(username, '持久化测试成员')
    group = client.request('groups', 'POST', {'name': '重启持久化验收'})
    message = client.send(group['id'], '重启后必须保留这条消息。')['message']
    file = client.upload(group['id'], 'restart.md', '# 持久化说明\n重启后文件仍需可下载和检索。')
    client.file_ready(group['id'], file['id'])
    output.write_text(json.dumps({'username': username, 'userId': user['id'], 'groupId': group['id'],
                                  'messageId': message['id'], 'fileId': file['id']}, ensure_ascii=False), encoding='utf-8')
    print('PASS prepared persistent message and indexed file', flush=True)


def verify(base, state):
    data = json.loads(state.read_text(encoding='utf-8'))
    client = Client(base)
    user = client.request('auth/login', 'POST', {'username': data['username'], 'password': 'group-test-password-123'})
    assert user['id'] == data['userId']
    group_id = data['groupId']
    messages = client.request(f'groups/{group_id}/messages?afterSeq=0')
    assert any(message['id'] == data['messageId'] for message in messages)
    files = client.request(f'groups/{group_id}/files')
    assert any(file['id'] == data['fileId'] and file['status'] == 'READY' for file in files)
    sources = client.request(f'groups/{group_id}/files/search?query=restart')
    assert sources and sources[0]['id'] == data['fileId']
    _, body = client.request(f"groups/{group_id}/files/{data['fileId']}/download", raw=True)
    assert '重启后' in body.decode('utf-8')
    print('PASS users, memberships, messages, file contents and vector retrieval survive restart', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('mode', choices=['prepare', 'verify'])
    parser.add_argument('--base', default='http://localhost:10012/api')
    parser.add_argument('--state', default='target/group-persistence-state.json')
    args = parser.parse_args()
    (prepare if args.mode == 'prepare' else verify)(args.base, Path(args.state))
