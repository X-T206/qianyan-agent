"""真实模型和官方Filesystem MCP的群文件阅读/比较验收，仅对隔离测试服务运行。"""
import argparse
import json
import time
import uuid
from group_http_smoke import Client


def wait_task(client, task_id):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        task = client.request(f'group-tasks/{task_id}')
        if task['status'] in ('COMPLETED', 'FAILED'):
            assert task['status'] == 'COMPLETED', task
            return task
        time.sleep(0.5)
    raise AssertionError('Document reading task timed out')


def answer(client, group_id, prompt):
    sent = client.send(group_id, prompt, mention=True)
    task = wait_task(client, sent['task']['id'])
    message_id = json.loads(task['result'])['messageId']
    return client.request(f'groups/{group_id}/messages/{message_id}')


def main(base):
    client = Client(base)
    client.register('mcp_reader_' + uuid.uuid4().hex[:8], '文件阅读验收成员')
    group = client.request('groups', 'POST', {'name': 'Filesystem MCP 阅读比较验收'})
    group_id = group['id']
    first = client.upload(group_id, '部署方案甲.md', '# 部署方案甲\n服务端口：10010\n缓存：Redis\n发布策略：先停服再发布\n验收口令：QY-ALPHA-731\n')
    second = client.upload(group_id, '部署方案乙.md', '# 部署方案乙\n服务端口：10012\n缓存：Redis\n发布策略：滚动发布\n验收口令：QY-BETA-946\n')
    client.file_ready(group_id, first['id']); client.file_ready(group_id, second['id'])
    reply = answer(client, group_id, '@千言 请先列出本群文件，然后使用compareGroupFiles实际阅读《部署方案甲.md》和《部署方案乙.md》，'
                   '逐项比较端口、缓存、发布策略、验收口令；分别引用两份文件。不要只根据向量检索片段回答。')
    assert '10010' in reply['content'] and '10012' in reply['content'], reply
    assert 'QY-ALPHA-731' in reply['content'] and 'QY-BETA-946' in reply['content'], reply
    citations = [source for source in reply['sources'] if source.get('type') == 'FILE' and source.get('lineStart')]
    assert {source['id'] for source in citations} == {first['id'], second['id']}, reply
    assert all(source['version'] == 1 for source in citations)
    print('PASS real Qwen lists and compares both documents through official read-only MCP with line citations', flush=True)

    read = answer(client, group_id, '@千言 使用readGroupFile阅读《部署方案甲.md》从第2行开始的3行原文，报告行号并引用文件。')
    assert '10010' in read['content'], read
    assert any(source['id'] == first['id'] and source.get('lineStart') == 2 for source in read['sources']), read
    print('PASS original text range reading produces the requested source line range', flush=True)

    client.upload(group_id, '部署方案甲.md', '# 部署方案甲\n服务端口：10020\n缓存：Redis\n发布策略：蓝绿发布\n验收口令：QY-ALPHA-NEW\n', file_id=first['id'])
    client.file_ready(group_id, first['id'])
    updated = answer(client, group_id, '@千言 重新用readGroupFile读取《部署方案甲.md》的完整原文，当前端口和验收口令是什么？请引用当前文件。')
    assert '10020' in updated['content'] and 'QY-ALPHA-NEW' in updated['content'], updated
    assert any(source['id'] == first['id'] and source['version'] == 2 and source.get('lineStart') for source in updated['sources']), updated
    print('PASS file replacement is read as version 2 rather than stale projection or conversation memory', flush=True)
    print(json.dumps({'groupId': group_id, 'comparisonMessageId': reply['id'], 'result': 'all MCP reading checks passed'}, ensure_ascii=False), flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--base', default='http://localhost:10013/api')
    main(parser.parse_args().base)
