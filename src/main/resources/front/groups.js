(() => {
  'use strict';
  const $ = (id) => document.getElementById(id);
  const base = new URL('../', location.href);
  const state = {
    user: null,
    groups: [],
    group: null,
    members: [],
    files: [],
    todos: [],
    tasks: [],
    messages: new Map(),
    botDrafts: new Map(),
    pendingMessages: [],
    stream: null,
    loadedFrom: 0,
    loadedTo: 0,
    initialLoaded: false,
    readTimer: null,
    visibleSeq: 0,
    authMode: 'login',
    groupMode: 'create',
    taskType: null,
    taskId: null,
    taskGroupId: null,
    editingTodo: null,
    replacingFile: null,
    sendingId: null,
    sendText: null,
    draftEditors: []
  };
  const statusText = {
    QUEUED: '等待处理',
    RUNNING: '处理中',
    PROCESSING: '解析中',
    COMPLETED: '已完成',
    FAILED: '失败',
    READY: '可检索',
    PENDING: '待处理',
    IN_PROGRESS: '进行中',
    CANCELLED: '已取消'
  };
  let observedMessages;
  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }
  function button(text, action, className = 'text-button') {
    const node = el('button', className, text);
    node.type = 'button';
    node.addEventListener('click', () => Promise.resolve().then(action).catch(showError));
    return node;
  }
  function initial(name) {
    return Array.from(name || '言')[0];
  }
  function date(value) {
    return value
      ? new Intl.DateTimeFormat('zh-CN', {
          month: '2-digit',
          day: '2-digit',
          hour: '2-digit',
          minute: '2-digit',
          hour12: false,
          timeZone: 'Asia/Shanghai'
        }).format(new Date(value))
      : '未指定';
  }
  function datetime(value) {
    if (!value) return '';
    const parts = new Intl.DateTimeFormat('sv-SE', {
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      hour12: false,
      timeZone: 'Asia/Shanghai'
    }).format(new Date(value));
    return parts.replace(' ', 'T');
  }
  function uid() {
    return crypto.randomUUID
      ? crypto.randomUUID()
      : Array.from(crypto.getRandomValues(new Uint8Array(20)), (v) => v.toString(16).padStart(2, '0')).join(
          ''
        );
  }
  function groupPath(suffix = '', groupId = state.group?.id) {
    if (!groupId) throw new Error('请先选择群组');
    return `groups/${encodeURIComponent(groupId)}${suffix}`;
  }
  function toast(message, error = false) {
    const node = el('div', `toast${error ? ' error' : ''}`, message);
    $('toasts').append(node);
    setTimeout(() => node.remove(), 4500);
  }
  function showError(error) {
    if (error?.name !== 'AbortError' && !error?.auth) toast(error?.message || '操作失败，请稍后重试', true);
  }
  async function busy(node, action) {
    const disabled = node.disabled;
    node.disabled = true;
    try {
      return await action();
    } finally {
      node.disabled = disabled;
    }
  }
  function showDialog(id) {
    if (!$(id).open) $(id).showModal();
  }
  function closeDialogs() {
    document.querySelectorAll('dialog[open]').forEach((node) => node.close());
  }
  function stopStream() {
    state.stream?.abort();
    state.stream = null;
  }
  function showLogin() {
    stopStream();
    state.user = null;
    state.group = null;
    state.groups = [];
    closeDialogs();
    renderIdentity();
    renderGroups();
    showEmpty();
    showDialog('authDialog');
  }
  async function api(path, options = {}) {
    const headers = new Headers(options.headers || {});
    let body = options.body;
    if (body !== undefined && !(body instanceof FormData)) {
      headers.set('Content-Type', 'application/json');
      body = JSON.stringify(body);
    }
    const response = await fetch(new URL(path, base), {
      ...options,
      body,
      headers,
      credentials: 'same-origin',
      cache: 'no-store'
    });
    let result;
    try {
      result = await response.json();
    } catch (_) {
      throw new Error(`服务响应异常（HTTP ${response.status}）`);
    }
    if (!response.ok || result.code !== 200) {
      const error = new Error(result.message || `请求失败（HTTP ${response.status}）`);
      if ([40100, 40102, 40103, 40104, 40105].includes(result.code)) {
        error.auth = true;
        showLogin();
      }
      throw error;
    }
    return result.data;
  }
  function renderIdentity() {
    $('userName').textContent = state.user?.displayName || '尚未登录';
    $('userAccount').textContent = state.user ? `@${state.user.username}` : '登录后开启协作';
    $('userAvatar').textContent = initial(state.user?.displayName);
    $('logout').hidden = !state.user;
  }
  function renderGroups() {
    $('groupList').replaceChildren();
    if (!state.groups.length) {
      $('groupList').append(el('p', 'empty-note', '还没有加入群组\n创建一个，或使用邀请码加入。'));
      return;
    }
    for (const group of state.groups) {
      const node = button(
        '',
        () => selectGroup(group.id),
        `group-item${state.group?.id === group.id ? ' active' : ''}`
      );
      node.setAttribute(
        'aria-label',
        `${group.name}${group.unreadCount ? `，${group.unreadCount} 条未读` : ''}`
      );
      node.append(el('span', 'group-item-symbol', '#'));
      const copy = el('span', 'group-item-copy');
      copy.append(
        el('strong', '', group.name),
        el('small', '', group.botEnabled ? '千言机器人已加入' : '机器人已关闭')
      );
      node.append(copy);
      if (group.unreadCount)
        node.append(el('span', 'badge', group.unreadCount > 99 ? '99+' : group.unreadCount));
      $('groupList').append(node);
    }
  }
  async function refreshGroups() {
    if (!state.user) return;
    const data = await api('groups');
    if (!state.user) return;
    state.groups = data;
    if (state.group) {
      const current = data.find((group) => group.id === state.group.id);
      if (current) {
        state.group = current;
        renderHeader();
      } else {
        stopStream();
        state.group = null;
        showEmpty();
      }
    }
    renderGroups();
  }
  function showEmpty() {
    $('chat').hidden = true;
    $('welcome').hidden = false;
    $('details').hidden = true;
    $('groupTitle').textContent = '群组空间';
    $('groupMeta').textContent = '让讨论有结论，让协作有进展';
    $('connection').hidden = true;
  }
  function renderHeader() {
    const group = state.group;
    if (!group) return;
    $('welcome').hidden = true;
    $('chat').hidden = false;
    $('connection').hidden = false;
    $('groupTitle').textContent = group.name;
    $('groupMeta').textContent = `${state.members.length} 位成员 · ${group.unreadCount || 0} 条未读`;
    $('announcement').textContent = group.announcement ? `群公告 · ${group.announcement}` : '';
    $('announcement').hidden = !group.announcement;
    $('summarize').disabled = !group.botEnabled;
    $('extractTodos').disabled = !group.botEnabled;
    $('mentionBot').disabled = !group.botEnabled;
    $('botHint').textContent = group.botEnabled ? '@千言，让我帮你整理和查找' : '群主已暂停机器人';
    $('inviteCode').value = group.inviteCode;
    $('groupDescription').textContent = group.announcement || '还没有群公告，新的共识从这里开始。';
    const owner = group.ownerId === state.user?.id;
    $('editGroup').hidden = !owner;
    $('rotateInvite').hidden = !owner;
    $('transferOwner').hidden = !owner;
    $('loadOlder').hidden = !state.loadedFrom || state.loadedFrom <= 1;
    const later = group.nextSeq > state.loadedTo;
    $('loadLater').hidden = !later;
    $('unseenBanner').hidden = !later;
  }
  function closeSidebar() {
    $('sidebar').classList.remove('open');
    $('sidebarShade').hidden = true;
  }
  async function selectGroup(groupId) {
    if (!state.user) {
      showLogin();
      return;
    }
    stopStream();
    closeSidebar();
    clearTimeout(state.readTimer);
    state.group = state.groups.find((group) => group.id === groupId) || { id: groupId };
    state.initialLoaded = false;
    state.messages.clear();
    state.botDrafts.clear();
    state.pendingMessages = [];
    state.loadedFrom = 0;
    state.loadedTo = 0;
    state.visibleSeq = 0;
    state.sendingId = null;
    state.sendText = null;
    $('messageInput').value = '';
    state.tasks = [];
    state.todos = [];
    state.files = [];
    $('fileSearchResults').replaceChildren();
    $('messages').replaceChildren();
    $('botDrafts').replaceChildren();
    $('connection').textContent = '连接中';
    $('connection').classList.remove('online');
    renderGroups();
    const [group, members] = await Promise.all([
      api(groupPath('', groupId)),
      api(groupPath('/members', groupId))
    ]);
    if (state.group?.id !== groupId) return;
    state.group = group;
    state.members = members;
    renderHeader();
    renderMembers();
    const controller = new AbortController();
    state.stream = controller;
    connectEvents(groupId, controller).catch(showError);
    const from = group.lastReadSeq < group.nextSeq ? Math.max(0, group.lastReadSeq - 10) : null;
    const messages = await api(
      groupPath(`/messages?limit=100${from === null ? '' : `&afterSeq=${from}`}`, groupId)
    );
    if (state.group?.id !== groupId) return;
    messages.forEach((message) => state.messages.set(message.id, message));
    state.loadedFrom = messages[0]?.seq || 0;
    state.loadedTo = messages.at(-1)?.seq || 0;
    const hadUnloadedMessages = group.nextSeq > state.loadedTo;
    state.initialLoaded = true;
    if (!hadUnloadedMessages) state.pendingMessages.sort((a, b) => a.seq - b.seq).forEach(acceptMessage);
    state.pendingMessages = [];
    renderMessages();
    renderHeader();
    const firstUnread = [...$('messages').children].find(
      (node) => Number(node.dataset.seq) > group.lastReadSeq
    );
    if (firstUnread && group.lastReadSeq < group.nextSeq) firstUnread.scrollIntoView({ block: 'start' });
    else scrollBottom();
    await Promise.all([refreshFiles(groupId), refreshTodos(groupId), refreshTasks(groupId)]);
    if (state.group?.id === groupId) syncAfterReconnect(groupId).catch(showError);
  }
  function scrollBottom() {
    $('messageScroll').scrollTop = $('messageScroll').scrollHeight;
  }
  function nearBottom() {
    const node = $('messageScroll');
    return node.scrollHeight - node.scrollTop - node.clientHeight < 100;
  }
  function acceptMessage(message) {
    if (message.groupId !== state.group?.id) return;
    if (!state.initialLoaded) {
      state.pendingMessages.push(message);
      return;
    }
    if (message.seq < state.loadedFrom || state.messages.has(message.id)) return;
    state.group.nextSeq = Math.max(state.group.nextSeq, message.seq);
    if (message.seq > state.loadedTo + 1) {
      renderHeader();
      return;
    }
    const bottom = nearBottom();
    const scroll = $('messageScroll').scrollTop;
    state.messages.set(message.id, message);
    state.loadedTo = Math.max(state.loadedTo, message.seq);
    state.loadedFrom = state.loadedFrom || message.seq;
    if (message.senderType === 'BOT') state.botDrafts.delete(message.clientRequestId);
    renderMessages();
    renderBotDrafts();
    renderHeader();
    if (bottom) scrollBottom();
    else $('messageScroll').scrollTop = scroll;
  }
  function renderContent(node, text, sources, groupId) {
    const pattern = /\[\[([MF]):([a-zA-Z0-9-]+)\]\]/g;
    let start = 0;
    let match;
    while ((match = pattern.exec(text)) !== null) {
      node.append(document.createTextNode(text.slice(start, match.index)));
      const source = sources.find(
        (source) => source.id === match[2] && source.type === (match[1] === 'M' ? 'MESSAGE' : 'FILE')
      );
      if (source)
        node.append(
          button(
            source.type === 'MESSAGE' ? `消息 #${source.seq || ''}` : source.title,
            () => showSource(source, groupId),
            'source-chip'
          )
        );
      else node.append(el('span', 'muted tiny', '（来源未核验或已变更）'));
      start = pattern.lastIndex;
    }
    node.append(document.createTextNode(text.slice(start)));
  }
  function renderMessages() {
    observedMessages?.disconnect();
    $('messages').replaceChildren();
    for (const message of [...state.messages.values()].sort((a, b) => a.seq - b.seq)) {
      const node = el(
        'article',
        `message${message.senderId === state.user?.id ? ' own' : ''}${message.senderType === 'BOT' ? ' bot' : ''}`
      );
      node.dataset.id = message.id;
      node.dataset.seq = message.seq;
      const avatar = el('div', 'message-avatar');
      if (message.senderType === 'BOT') {
        const img = el('img');
        img.src = 'ai-avatar.jpg';
        img.alt = '千言';
        avatar.append(img);
      } else avatar.textContent = initial(message.senderName);
      const body = el('div', 'message-body');
      const meta = el('div', 'message-meta');
      meta.append(el('strong', '', message.senderName));
      if (message.senderType === 'BOT') meta.append(el('span', 'bot-badge', 'AI'));
      const time = el('time', '', date(message.createdAt));
      time.dateTime = message.createdAt;
      time.title = `消息 #${message.seq} · 北京时间`;
      meta.append(time);
      const content = el('div', 'message-text');
      renderContent(content, message.content, message.sources || [], message.groupId);
      body.append(meta, content);
      node.append(avatar, body);
      $('messages').append(node);
    }
    observedMessages = new IntersectionObserver(
      (entries) => {
        if (!state.initialLoaded || document.hidden || document.querySelector('dialog[open]')) return;
        for (const entry of entries)
          if (entry.isIntersecting)
            state.visibleSeq = Math.max(state.visibleSeq, Number(entry.target.dataset.seq));
        clearTimeout(state.readTimer);
        state.readTimer = setTimeout(markVisibleRead, 500);
      },
      { root: $('messageScroll'), threshold: 0.25 }
    );
    [...$('messages').children].forEach((node) => observedMessages.observe(node));
  }
  async function markVisibleRead() {
    const group = state.group;
    const seq = state.visibleSeq;
    if (
      !group ||
      document.hidden ||
      document.querySelector('dialog[open]') ||
      seq <= (group.lastReadSeq || 0)
    )
      return;
    try {
      await api(groupPath('/read', group.id), { method: 'POST', body: { seq } });
      if (state.group?.id === group.id) {
        state.group.lastReadSeq = Math.max(seq, state.group.lastReadSeq);
        await refreshGroups();
      }
    } catch (error) {
      showError(error);
    }
  }
  async function loadMessages(direction) {
    if (!state.group || !state.initialLoaded) return;
    const groupId = state.group.id;
    const scroll = $('messageScroll');
    const height = scroll.scrollHeight;
    const top = scroll.scrollTop;
    const query = direction === 'older' ? `beforeSeq=${state.loadedFrom}` : `afterSeq=${state.loadedTo}`;
    const messages = await api(groupPath(`/messages?${query}&limit=100`, groupId));
    if (state.group?.id !== groupId) return;
    messages.forEach((message) => state.messages.set(message.id, message));
    if (messages.length) {
      state.loadedFrom = Math.min(state.loadedFrom || messages[0].seq, messages[0].seq);
      state.loadedTo = Math.max(state.loadedTo, messages.at(-1).seq);
    }
    renderMessages();
    renderHeader();
    if (direction === 'older') scroll.scrollTop = top + scroll.scrollHeight - height;
    else scroll.scrollTop = top;
    if (!messages.length && direction === 'older') $('loadOlder').hidden = true;
  }
  function renderBotDrafts() {
    $('botDrafts').replaceChildren();
    for (const [id, text] of state.botDrafts) {
      const node = el('div', 'bot-draft');
      node.append(el('strong', 'loading-dot', '千言正在整理'));
      const content = el('div');
      renderContent(content, text || '正在查找本群资料…', [], state.group.id);
      node.append(content);
      $('botDrafts').append(node);
    }
  }
  async function pause(ms, signal) {
    await new Promise((resolve) => {
      const abort = () => {
        clearTimeout(timer);
        resolve();
      };
      const timer = setTimeout(() => {
        signal.removeEventListener('abort', abort);
        resolve();
      }, ms);
      signal.addEventListener('abort', abort, { once: true });
    });
  }
  async function connectEvents(groupId, controller) {
    const signal = controller.signal;
    while (!signal.aborted && state.user && state.group?.id === groupId) {
      try {
        const response = await fetch(new URL(groupPath('/events', groupId), base), {
          credentials: 'same-origin',
          headers: { Accept: 'text/event-stream' },
          signal,
          cache: 'no-store'
        });
        if (!response.ok || !response.headers.get('content-type')?.includes('text/event-stream')) {
          await api('auth/me');
          throw new Error('实时连接暂不可用');
        }
        $('connection').textContent = '实时连接';
        $('connection').classList.add('online');
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let buffer = '';
        const emit = (raw) => {
          let type = 'message';
          const data = [];
          for (const line of raw.split('\n')) {
            if (line.startsWith('event:')) type = line.slice(6).trim();
            if (line.startsWith('data:')) data.push(line.slice(5).trimStart());
          }
          if (data.length) {
            try {
              handleEvent(groupId, type, JSON.parse(data.join('\n')));
            } catch (error) {
              showError(error);
            }
          }
        };
        while (!signal.aborted) {
          const { value, done } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true });
          buffer = buffer.replace(/\r\n/g, '\n');
          if (buffer.length > 1_000_000) throw new Error('实时事件过大，正在重新连接');
          let boundary;
          while ((boundary = buffer.indexOf('\n\n')) !== -1) {
            emit(buffer.slice(0, boundary));
            buffer = buffer.slice(boundary + 2);
          }
        }
      } catch (error) {
        if (signal.aborted || error.auth) return;
      }
      if (!signal.aborted && state.group?.id === groupId) {
        $('connection').textContent = '重新连接中';
        $('connection').classList.remove('online');
        await pause(1500, signal);
      }
    }
  }
  function handleEvent(groupId, type, value) {
    if (state.group?.id !== groupId) return;
    if (type === 'ready') {
      if (state.initialLoaded) syncAfterReconnect(groupId).catch(showError);
      return;
    }
    if (type === 'message.created') {
      acceptMessage(value);
      refreshGroups().catch(showError);
    }
    if (type === 'bot.started') {
      state.botDrafts.set(value.taskId, '');
      renderBotDrafts();
    }
    if (type === 'bot.delta') {
      const bottom = nearBottom();
      state.botDrafts.set(value.taskId, (state.botDrafts.get(value.taskId) || '') + value.text);
      renderBotDrafts();
      if (bottom) scrollBottom();
    }
    if (type === 'task.updated') {
      const index = state.tasks.findIndex((task) => task.id === value.id);
      if (index >= 0) state.tasks[index] = value;
      else state.tasks.unshift(value);
      if (['COMPLETED', 'FAILED'].includes(value.status)) {
        state.botDrafts.delete(value.id);
        renderBotDrafts();
      }
      renderTasks();
      if (value.id === state.taskId) renderTask(value);
    }
    if (type === 'read.updated') {
      state.group.lastReadSeq = Math.max(state.group.lastReadSeq || 0, value.seq);
      refreshGroups().catch(showError);
    }
    if (type === 'files.updated') refreshFiles(groupId).catch(showError);
    if (type === 'todos.updated') refreshTodos(groupId).catch(showError);
    if (type === 'members.updated' || type === 'group.updated') refreshCurrent(groupId).catch(showError);
  }
  async function refreshCurrent(groupId) {
    const [group, members] = await Promise.all([
      api(groupPath('', groupId)),
      api(groupPath('/members', groupId))
    ]);
    if (state.group?.id !== groupId) return;
    state.group = group;
    state.members = members;
    renderHeader();
    renderMembers();
    await refreshGroups();
  }
  async function syncAfterReconnect(groupId) {
    if (state.group?.id !== groupId || !state.initialLoaded) return;
    const hadLater = state.group.nextSeq > state.loadedTo;
    await refreshCurrent(groupId);
    if (state.group?.id === groupId && !hadLater) await loadMessages('later');
    await refreshTasks(groupId);
  }
  function openGroupDialog(mode) {
    if (!state.user) {
      showLogin();
      return;
    }
    state.groupMode = mode;
    $('groupDialogTitle').textContent = mode === 'create' ? '创建群组' : '加入群组';
    $('groupNameField').hidden = mode !== 'create';
    $('joinCodeField').hidden = mode === 'create';
    $('newGroupName').required = mode === 'create';
    $('joinCode').required = mode !== 'create';
    $('groupSubmit').textContent = mode === 'create' ? '创建群组' : '加入群组';
    $('groupError').textContent = '';
    showDialog('groupDialog');
    (mode === 'create' ? $('newGroupName') : $('joinCode')).focus();
  }
  function setAuthMode(mode) {
    state.authMode = mode;
    $('authTitle').textContent = mode === 'login' ? '欢迎回来' : '开始和团队一起协作';
    $('authDescription').textContent =
      mode === 'login' ? '登录后，继续你和团队的讨论。' : '创建一个账号，加入你的第一个群组。';
    $('nicknameField').hidden = mode === 'login';
    $('authNickname').required = mode === 'register';
    $('authPassword').autocomplete = mode === 'login' ? 'current-password' : 'new-password';
    $('authSubmit').textContent = mode === 'login' ? '登录' : '创建账号';
    $('loginTab').classList.toggle('active', mode === 'login');
    $('registerTab').classList.toggle('active', mode === 'register');
    $('authError').textContent = '';
  }
  function setTab(tab) {
    $('details').hidden = false;
    document.querySelectorAll('[data-tab]').forEach((node) => {
      const active = node.dataset.tab === tab;
      node.classList.toggle('active', active);
      node.setAttribute('aria-selected', String(active));
    });
    for (const key of ['info', 'todos', 'files']) $(`${key}Panel`).hidden = key !== tab;
  }
  function renderMembers() {
    $('memberCount').textContent = `${state.members.length} 人`;
    $('memberList').replaceChildren();
    for (const member of state.members) {
      const node = el('div', 'member');
      node.append(el('span', 'message-avatar', initial(member.displayName)));
      const copy = el('div', 'member-copy');
      copy.append(
        el('strong', '', `${member.displayName}${member.userId === state.user?.id ? '（我）' : ''}`),
        el('small', '', member.role === 'OWNER' ? '群主' : `@${member.username}`)
      );
      node.append(copy);
      if (state.group?.ownerId === state.user?.id && member.userId !== state.user.id)
        node.append(
          button(
            '×',
            async () => {
              if (await confirm('移出成员', `确认将 ${member.displayName} 移出本群？`)) {
                await api(groupPath(`/members/${member.userId}`), { method: 'DELETE' });
                await refreshCurrent(state.group.id);
              }
            },
            'icon'
          )
        );
      $('memberList').append(node);
    }
  }
  async function confirm(title, text, extra) {
    $('confirmTitle').textContent = title;
    $('confirmText').textContent = text;
    $('confirmExtra').replaceChildren();
    if (extra) $('confirmExtra').append(extra);
    showDialog('confirmDialog');
    return await new Promise((resolve) => {
      const finish = (result) => {
        $('confirmDialog').close();
        resolve(result);
      };
      $('confirmAccept').onclick = () => finish(true);
      $('confirmCancel').onclick = () => finish(false);
      $('confirmDialog').oncancel = (event) => {
        event.preventDefault();
        finish(false);
      };
    });
  }
  async function refreshFiles(groupId = state.group?.id) {
    if (!groupId) return;
    const files = await api(groupPath('/files', groupId));
    if (state.group?.id === groupId) {
      state.files = files;
      renderFiles();
    }
  }
  function renderFiles() {
    $('fileList').replaceChildren();
    if (!state.files.length) {
      $('fileList').append(el('p', 'empty-note', '还没有群文件。上传资料后，就可以向千言提问了。'));
      return;
    }
    for (const file of state.files) {
      const card = el('article', 'file-card');
      card.append(el('h3', '', file.name));
      const meta = el('div', 'card-meta');
      meta.append(
        el('span', `status-pill ${file.status}`, statusText[file.status] || file.status),
        el('span', '', `v${file.version} · ${Math.max(1, Math.ceil(file.sizeBytes / 1024))} KB`)
      );
      card.append(meta);
      if (file.errorMessage) card.append(el('p', 'form-error', file.errorMessage));
      const actions = el('div', 'card-actions');
      const groupId = state.group.id;
      actions.append(button('下载', () => downloadFile(groupId, file.id, file.name)));
      if (file.uploadedBy === state.user.id || state.group.ownerId === state.user.id) {
        if (file.status === 'FAILED')
          actions.append(
            button('重试解析', async () => {
              await api(groupPath(`/files/${file.id}/retry`, groupId), { method: 'POST' });
              await refreshFiles(groupId);
            })
          );
        if (['READY', 'FAILED'].includes(file.status))
          actions.append(
            button('更新版本', () => {
              state.replacingFile = { id: file.id, groupId };
              $('fileInput').click();
            })
          );
        actions.append(
          button(
            '删除',
            async () => {
              if (await confirm('删除群文件', `删除「${file.name}」后将立即停止检索，确认删除？`)) {
                await api(groupPath(`/files/${file.id}`, groupId), { method: 'DELETE' });
                await refreshFiles(groupId);
              }
            },
            'danger'
          )
        );
      }
      card.append(actions);
      $('fileList').append(card);
    }
  }
  async function downloadFile(groupId, fileId, name) {
    const response = await fetch(new URL(groupPath(`/files/${fileId}/download`, groupId), base), {
      credentials: 'same-origin',
      cache: 'no-store'
    });
    if (!response.ok || response.headers.get('content-type')?.includes('application/json')) {
      let data = {};
      try {
        data = await response.json();
      } catch (_) {}
      throw new Error(data.message || '文件下载失败');
    }
    const url = URL.createObjectURL(await response.blob());
    const anchor = el('a');
    anchor.href = url;
    anchor.download = name;
    document.body.append(anchor);
    anchor.click();
    anchor.remove();
    setTimeout(() => URL.revokeObjectURL(url), 30000);
  }
  async function showSource(source, groupId = state.group?.id) {
    $('sourceBody').replaceChildren();
    $('sourceTitle').textContent = source.type === 'MESSAGE' ? '消息来源' : source.title;
    showDialog('sourceDialog');
    if (source.type === 'MESSAGE') {
      const message = await api(groupPath(`/messages/${source.id}`, groupId));
      $('sourceBody').append(
        el('p', 'muted tiny', `${message.senderName} · ${date(message.createdAt)} · 消息 #${message.seq}`),
        el('div', 'source-full-text', message.content)
      );
    } else {
      $('sourceBody').append(
        el(
          'p',
          'muted tiny',
          `文件 v${source.version || 1}${source.page ? ` · 第 ${source.page} 页` : ''}${source.lineStart ? ` · 原文行 ${source.lineStart}～${source.lineEnd}` : ''}`
        ),
        el('div', 'source-full-text', source.excerpt || '')
      );
      $('sourceBody').append(
        button('下载当前版本', () => downloadFile(groupId, source.id, source.title), 'secondary')
      );
    }
  }
  function sourceButton(source, groupId) {
    return button(
      source.type === 'MESSAGE'
        ? `原消息 #${source.seq || ''}`
        : `${source.title}${source.page ? ` · p${source.page}` : ''}`,
      () => showSource(source, groupId),
      'source-chip'
    );
  }
  async function refreshTodos(groupId = state.group?.id) {
    if (!groupId) return;
    const todos = await api(groupPath('/todos', groupId));
    if (state.group?.id === groupId) {
      state.todos = todos;
      renderTodos();
    }
  }
  function memberName(id) {
    return (
      state.members.find((member) => member.userId === id)?.displayName || (id ? '已离群成员' : '未指派')
    );
  }
  function renderTodos() {
    $('todoCount').textContent =
      state.todos.filter((todo) => ['PENDING', 'IN_PROGRESS'].includes(todo.status)).length || '';
    const filter = $('todoFilter').value;
    const todos = state.todos.filter(
      (todo) =>
        filter === 'all' ||
        (filter === 'mine'
          ? todo.assigneeId === state.user?.id || todo.createdBy === state.user?.id
          : ['PENDING', 'IN_PROGRESS'].includes(todo.status))
    );
    $('todoList').replaceChildren();
    if (!todos.length) {
      $('todoList').append(el('p', 'empty-note', '这里还没有待办。\n可以从群消息中提取，确认后加入。'));
      return;
    }
    for (const todo of todos) {
      const card = el('article', 'todo-card');
      card.append(el('h3', '', todo.title));
      const meta = el('div', 'card-meta');
      meta.append(
        el('span', `status-pill ${todo.status}`, statusText[todo.status]),
        el('span', '', memberName(todo.assigneeId)),
        el('span', '', `截止：${date(todo.dueAt)}`)
      );
      card.append(meta);
      const sources = el('div', 'source-buttons');
      for (const id of todo.sourceMessageIds || [])
        sources.append(sourceButton({ type: 'MESSAGE', id }, state.group.id));
      card.append(sources);
      if ([todo.createdBy, todo.assigneeId, state.group.ownerId].includes(state.user.id)) {
        const actions = el('div', 'card-actions');
        actions.append(button('编辑待办', () => editTodo(todo)));
        card.append(actions);
      }
      $('todoList').append(card);
    }
  }
  function assigneeSelect(selected) {
    const select = el('select');
    const none = el('option', '', '未指派');
    none.value = '';
    select.append(none);
    for (const member of state.members) {
      const option = el('option', '', `${member.displayName} (@${member.username})`);
      option.value = member.userId;
      select.append(option);
    }
    select.value = selected || '';
    return select;
  }
  function editTodo(todo) {
    state.editingTodo = { ...todo };
    $('todoTitle').value = todo.title;
    $('todoAssignee').replaceChildren(...assigneeSelect(todo.assigneeId).children);
    $('todoAssignee').value = todo.assigneeId || '';
    $('todoDue').value = datetime(todo.dueAt);
    $('todoStatus').value = todo.status;
    showDialog('todoDialog');
  }
  async function refreshTasks(groupId = state.group?.id) {
    if (!groupId) return;
    const tasks = await api(groupPath('/tasks', groupId));
    if (state.group?.id === groupId) {
      state.tasks = tasks;
      renderTasks();
      const current = tasks.find((task) => task.id === state.taskId);
      if (current) renderTask(current);
    }
  }
  function renderTasks() {
    $('taskList').replaceChildren();
    if (!state.tasks.length) {
      $('taskList').append(el('p', 'empty-note', '机器人任务将在这里显示。'));
      return;
    }
    for (const task of state.tasks.slice(0, 10)) {
      const card = el('article', 'task-card');
      const type =
        task.taskType === 'BOT'
          ? '群内问答'
          : task.taskType === 'SUMMARIZE'
            ? '私人未读摘要'
            : '私人待办草稿';
      card.append(el('h3', '', type));
      const meta = el('div', 'card-meta');
      meta.append(
        el('span', `status-pill ${task.status}`, statusText[task.status] || task.status),
        el('span', '', date(task.createdAt))
      );
      card.append(meta);
      if (task.errorMessage) card.append(el('p', 'form-error', task.errorMessage));
      const actions = el('div', 'card-actions');
      if (task.taskType !== 'BOT') actions.append(button('查看结果', () => openExistingTask(task)));
      if (task.status === 'FAILED' && task.userId === state.user.id)
        actions.append(
          button('重试', async () => {
            const next = await api(`group-tasks/${task.id}/retry`, { method: 'POST' });
            if (task.taskType !== 'BOT') openExistingTask(next);
            await refreshTasks(task.groupId);
          })
        );
      card.append(actions);
      $('taskList').append(card);
    }
  }
  async function openTask(type) {
    if (!state.group) return;
    const group = await api(groupPath(''));
    if (state.group?.id !== group.id) return;
    state.group = group;
    state.taskType = type;
    state.taskId = null;
    state.taskGroupId = group.id;
    state.draftEditors = [];
    $('taskTitle').textContent = type === 'SUMMARIZE' ? '总结未读消息' : '从群消息提取待办';
    $('taskPrivacy').textContent =
      type === 'SUMMARIZE'
        ? '摘要仅你可见；不会自动标记已读，可在整理后主动分享。'
        : '先生成私人草稿，由你确认内容、负责人和时间后，才会加入群待办。';
    $('rangeFrom').value = type === 'SUMMARIZE' ? group.lastReadSeq : Math.max(0, group.nextSeq - 100);
    $('rangeTo').value = group.nextSeq;
    $('rangeTo').max = group.nextSeq;
    $('taskRangeForm').hidden = false;
    $('taskState').textContent =
      type === 'SUMMARIZE'
        ? '将整理指定范围内其他成员的讨论。单次最多 2000 条。'
        : '默认提取最近 100 条消息，可调整范围。单次最多 2000 条。';
    $('taskResult').replaceChildren();
    $('taskResult').dataset.renderedTask = '';
    $('taskActions').replaceChildren();
    showDialog('taskDialog');
  }
  function openExistingTask(task) {
    state.taskType = task.taskType;
    state.taskId = task.id;
    state.taskGroupId = task.groupId;
    $('taskTitle').textContent = task.taskType === 'SUMMARIZE' ? '私人未读摘要' : '私人待办草稿';
    $('taskPrivacy').textContent = '仅你可见；确认操作后才会分享或写入群待办。';
    $('taskRangeForm').hidden = true;
    showDialog('taskDialog');
    renderTask(task);
  }
  function renderTask(task) {
    if (task.id !== state.taskId) return;
    $('taskState').classList.toggle('loading-dot', ['QUEUED', 'RUNNING'].includes(task.status));
    $('taskState').textContent =
      task.errorMessage ||
      (task.status === 'COMPLETED'
        ? '整理完成'
        : task.status === 'RUNNING'
          ? '千言正在整理消息…'
          : '已加入处理队列…');
    if (task.status !== 'COMPLETED') return;
    if ($('taskResult').dataset.renderedTask === `${task.id}:${task.updatedAt}`) return;
    $('taskResult').dataset.renderedTask = `${task.id}:${task.updatedAt}`;
    $('taskResult').replaceChildren();
    $('taskActions').replaceChildren();
    let result;
    try {
      result = JSON.parse(task.result);
    } catch (_) {
      $('taskState').textContent = '结果格式异常，请重试';
      return;
    }
    const meta = el(
      'p',
      'task-result-meta',
      `消息范围：#${task.fromSeq + 1}～#${task.toSeq}${result.messageCount !== undefined ? ` · ${result.messageCount} 条讨论` : ''}`
    );
    $('taskResult').append(meta);
    if (task.taskType === 'SUMMARIZE') {
      const summary = el('div', 'task-summary');
      renderContent(summary, result.summary, result.sources || [], task.groupId);
      $('taskResult').append(summary);
      if (result.sources?.length) {
        const details = el('details');
        details.append(el('summary', 'text-button', `查看 ${result.sources.length} 条消息依据`));
        const list = el('div', 'source-buttons');
        result.sources.forEach((source) => list.append(sourceButton(source, task.groupId)));
        details.append(list);
        $('taskResult').append(details);
      }
      $('taskActions').append(
        button(
          '标记此范围已读',
          async () => {
            await api(groupPath('/read', task.groupId), { method: 'POST', body: { seq: task.toSeq } });
            await refreshGroups();
            toast('已更新已读位置');
          },
          'secondary'
        )
      );
      $('taskActions').append(
        button(
          '分享摘要至群内',
          async () => {
            if (await confirm('分享摘要', '确认将这份摘要作为你的消息发送到群内？')) {
              await api(groupPath('/messages', task.groupId), {
                method: 'POST',
                body: {
                  content: `【群聊摘要】\n${result.summary}`.slice(0, 8000),
                  clientRequestId: `share-${task.id}`,
                  mentionsBot: false
                }
              });
              toast('摘要已分享至群内');
            }
          },
          'primary'
        )
      );
    } else {
      state.draftEditors = [];
      if (!result.drafts?.length) {
        $('taskResult').append(el('p', 'empty-note', '没有发现明确的待办事项。'));
        return;
      }
      for (const draft of result.drafts) {
        const card = el('article', 'draft-card');
        const titleRow = el('div', 'draft-title');
        const check = el('input');
        check.type = 'checkbox';
        check.checked = !draft.existingTodoId;
        check.disabled = !!draft.existingTodoId;
        check.setAttribute('aria-label', `选择待办：${draft.title}`);
        const title = el('textarea');
        title.rows = 2;
        title.maxLength = 500;
        title.value = draft.title;
        title.setAttribute('aria-label', '草稿任务内容');
        titleRow.append(check, title);
        card.append(titleRow);
        const fields = el('div', 'draft-fields');
        const whoLabel = el('label', '', '负责人');
        const who = assigneeSelect(draft.assigneeId);
        who.setAttribute('aria-label', '草稿负责人');
        whoLabel.append(who);
        const dueLabel = el('label', '', '截止时间（北京时间）');
        const due = el('input');
        due.type = 'datetime-local';
        due.value = datetime(draft.dueAt);
        due.setAttribute('aria-label', '草稿截止时间');
        dueLabel.append(due);
        fields.append(whoLabel, dueLabel);
        card.append(fields);
        if (draft.existingTodoId) card.append(el('p', 'muted tiny', '该任务已存在，无需重复添加'));
        const sources = el('div', 'source-buttons');
        draft.sourceMessageIds.forEach((id) =>
          sources.append(sourceButton({ type: 'MESSAGE', id }, task.groupId))
        );
        card.append(sources);
        $('taskResult').append(card);
        state.draftEditors.push({ draft, check, title, who, due });
      }
      const accept = button(
        '确认选中待办',
        async () => {
          const drafts = state.draftEditors
            .filter((row) => row.check.checked && !row.check.disabled)
            .map((row) => ({
              ...row.draft,
              title: row.title.value.trim(),
              assigneeId: row.who.value || null,
              dueAt: row.due.value ? `${row.due.value}:00+08:00` : null
            }));
          if (!drafts.length) {
            toast('请先选中需要创建的待办');
            return;
          }
          await busy(accept, async () => {
            const created = await api(groupPath('/todos/confirm', task.groupId), {
              method: 'POST',
              body: { taskId: task.id, drafts }
            });
            state.draftEditors.forEach((row) => {
              if (drafts.some((draft) => draft.draftId === row.draft.draftId)) {
                row.check.disabled = true;
                row.check.checked = false;
              }
            });
            toast(`已确认 ${created.length} 项待办`);
            if (state.group?.id === task.groupId) await refreshTodos(task.groupId);
          });
        },
        'primary'
      );
      $('taskActions').append(accept);
    }
  }

  $('authForm').addEventListener('submit', async (event) => {
    event.preventDefault();
    $('authError').textContent = '';
    await busy($('authSubmit'), async () => {
      try {
        state.user = await api(`auth/${state.authMode}`, {
          method: 'POST',
          body: {
            username: $('authUsername').value.trim(),
            password: $('authPassword').value,
            displayName: $('authNickname').value.trim() || undefined
          }
        });
        $('authPassword').value = '';
        $('authDialog').close();
        renderIdentity();
        await refreshGroups();
        if (state.groups.length) await selectGroup(state.groups[0].id);
      } catch (error) {
        $('authError').textContent = error.message;
      }
    });
  });
  $('authDialog').addEventListener('cancel', (event) => event.preventDefault());
  $('loginTab').onclick = () => setAuthMode('login');
  $('registerTab').onclick = () => setAuthMode('register');
  $('groupForm').addEventListener('submit', async (event) => {
    event.preventDefault();
    await busy($('groupSubmit'), async () => {
      try {
        const group = await api(state.groupMode === 'create' ? 'groups' : 'groups/join', {
          method: 'POST',
          body:
            state.groupMode === 'create'
              ? { name: $('newGroupName').value.trim() }
              : { inviteCode: $('joinCode').value.trim() }
        });
        $('groupDialog').close();
        $('newGroupName').value = '';
        $('joinCode').value = '';
        await refreshGroups();
        await selectGroup(group.id);
      } catch (error) {
        $('groupError').textContent = error.message;
      }
    });
  });
  $('messageForm').addEventListener('submit', async (event) => {
    event.preventDefault();
    const content = $('messageInput').value.trim();
    if (!content || !state.group || $('sendMessage').disabled) return;
    const groupId = state.group.id;
    if (state.sendText !== content) {
      state.sendingId = uid();
      state.sendText = content;
    }
    await busy($('sendMessage'), async () => {
      try {
        const result = await api(groupPath('/messages', groupId), {
          method: 'POST',
          body: { content, clientRequestId: state.sendingId, mentionsBot: content.includes('@千言') }
        });
        if (state.group?.id === groupId) {
          $('messageInput').value = '';
          state.sendText = null;
          state.sendingId = null;
          acceptMessage(result.message);
          if (result.task) {
            state.tasks.unshift(result.task);
            renderTasks();
          }
        }
      } catch (error) {
        showError(error);
      }
    });
  });
  $('messageInput').addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
      event.preventDefault();
      $('messageForm').requestSubmit();
    }
  });
  $('mentionBot').onclick = () => {
    if (!$('messageInput').value.includes('@千言'))
      $('messageInput').value = `@千言 ${$('messageInput').value}`;
    $('messageInput').focus();
  };
  $('taskRangeForm').addEventListener('submit', async (event) => {
    event.preventDefault();
    const fromSeq = Number($('rangeFrom').value),
      toSeq = Number($('rangeTo').value);
    if (
      !Number.isSafeInteger(fromSeq) ||
      !Number.isSafeInteger(toSeq) ||
      fromSeq < 0 ||
      toSeq < fromSeq ||
      toSeq - fromSeq > 2000
    ) {
      toast('请选择有效的消息范围，单次最多 2000 条', true);
      return;
    }
    await busy($('startTask'), async () => {
      try {
        const task = await api(
          groupPath(state.taskType === 'SUMMARIZE' ? '/summary' : '/todo-drafts', state.taskGroupId),
          { method: 'POST', body: { fromSeq, toSeq } }
        );
        state.taskId = task.id;
        $('taskRangeForm').hidden = true;
        $('taskResult').dataset.renderedTask = '';
        renderTask(task);
        await refreshTasks(state.taskGroupId);
      } catch (error) {
        showError(error);
      }
    });
  });
  $('todoForm').addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!state.editingTodo) return;
    try {
      await api(groupPath(`/todos/${state.editingTodo.id}`, state.editingTodo.groupId), {
        method: 'PATCH',
        body: {
          title: $('todoTitle').value.trim(),
          assigneeId: $('todoAssignee').value,
          dueAt: $('todoDue').value ? `${$('todoDue').value}:00+08:00` : '',
          status: $('todoStatus').value
        }
      });
      $('todoDialog').close();
      await refreshTodos();
    } catch (error) {
      showError(error);
    }
  });
  $('fileInput').addEventListener('change', async () => {
    const file = $('fileInput').files[0];
    const replacing = state.replacingFile;
    state.replacingFile = null;
    $('fileInput').value = '';
    if (!file || !state.group) return;
    const groupId = replacing?.groupId || state.group.id;
    if (file.size > 20 * 1024 * 1024) {
      toast('单个文件不能超过 20MB', true);
      return;
    }
    $('uploadState').textContent = '正在上传…';
    try {
      const body = new FormData();
      body.append('file', file);
      await api(groupPath(`/files${replacing ? `/${replacing.id}` : ''}`, groupId), {
        method: replacing ? 'PUT' : 'POST',
        body
      });
      toast('文件已上传，正在解析');
      await refreshFiles(groupId);
    } catch (error) {
      showError(error);
    } finally {
      $('uploadState').textContent = '上传后自动解析，成员可按内容检索。';
    }
  });
  $('fileSearchForm').addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!state.group) return;
    const query = $('fileQuery').value.trim();
    if (!query) return;
    const groupId = state.group.id;
    $('fileSearchResults').replaceChildren(el('p', 'muted tiny', '正在检索本群文件…'));
    try {
      const sources = await api(groupPath(`/files/search?query=${encodeURIComponent(query)}`, groupId));
      if (state.group?.id !== groupId) return;
      $('fileSearchResults').replaceChildren();
      if (!sources.length)
        $('fileSearchResults').append(
          el('p', 'empty-note', '没有找到相关片段。请确认文件已显示“可检索”，或调整关键词。')
        );
      for (const source of sources) {
        const card = el('article', 'source-card');
        card.append(sourceButton(source, groupId), el('p', '', source.excerpt));
        $('fileSearchResults').append(card);
      }
    } catch (error) {
      $('fileSearchResults').replaceChildren();
      showError(error);
    }
  });
  $('settingsForm').addEventListener('submit', async (event) => {
    event.preventDefault();
    try {
      await api(groupPath(''), {
        method: 'PATCH',
        body: {
          name: $('settingsName').value.trim(),
          announcement: $('settingsAnnouncement').value,
          botEnabled: $('settingsBot').checked
        }
      });
      $('settingsDialog').close();
      await refreshCurrent(state.group.id);
    } catch (error) {
      showError(error);
    }
  });
  $('editGroup').onclick = () => {
    if (!state.group) return;
    $('settingsName').value = state.group.name;
    $('settingsAnnouncement').value = state.group.announcement;
    $('settingsBot').checked = state.group.botEnabled;
    showDialog('settingsDialog');
  };
  $('copyInvite').onclick = async () => {
    try {
      await navigator.clipboard.writeText($('inviteCode').value);
      toast('邀请码已复制');
    } catch (_) {
      $('inviteCode').select();
      toast('请复制已选中的邀请码');
    }
  };
  $('rotateInvite').onclick = async () => {
    try {
      if (await confirm('更新邀请码', '更新后，旧邀请码将失效。确认更新？')) {
        await api(groupPath('/invite/rotate'), { method: 'POST' });
        await refreshCurrent(state.group.id);
        toast('邀请码已更新');
      }
    } catch (error) {
      showError(error);
    }
  };
  $('leaveGroup').onclick = async () => {
    try {
      if (!state.group) return;
      if (state.group.ownerId === state.user.id) {
        toast('请先将群主身份转让给其他成员');
        return;
      }
      const groupId = state.group.id;
      if (await confirm('退出群组', '退出后将无法继续访问本群消息、文件和待办。')) {
        await api(groupPath(`/members/${state.user.id}`, groupId), { method: 'DELETE' });
        stopStream();
        state.group = null;
        showEmpty();
        await refreshGroups();
      }
    } catch (error) {
      showError(error);
    }
  };
  $('transferOwner').onclick = async () => {
    try {
      const choices = state.members.filter((member) => member.userId !== state.user.id);
      if (!choices.length) {
        toast('请先邀请其他成员');
        return;
      }
      const select = assigneeSelect();
      select.firstElementChild.textContent = '请选择新群主';
      if (await confirm('转让群主身份', '转让后你将成为普通成员。请选择本群成员：', select)) {
        if (!select.value) {
          toast('尚未选择成员');
          return;
        }
        await api(groupPath('/owner'), { method: 'PUT', body: { userId: select.value } });
        await refreshCurrent(state.group.id);
      }
    } catch (error) {
      showError(error);
    }
  };
  $('logout').onclick = async () => {
    try {
      await api('auth/logout', { method: 'POST' });
      showLogin();
    } catch (error) {
      showError(error);
    }
  };
  $('createGroup').onclick = () => openGroupDialog('create');
  $('welcomeCreate').onclick = () => openGroupDialog('create');
  $('joinGroup').onclick = () => openGroupDialog('join');
  $('welcomeJoin').onclick = () => openGroupDialog('join');
  $('summarize').onclick = () => openTask('SUMMARIZE').catch(showError);
  $('extractTodos').onclick = () => openTask('EXTRACT_TODOS').catch(showError);
  $('extractFromPanel').onclick = () => openTask('EXTRACT_TODOS').catch(showError);
  $('loadOlder').onclick = () => busy($('loadOlder'), () => loadMessages('older')).catch(showError);
  $('loadLater').onclick = () => busy($('loadLater'), () => loadMessages('later')).catch(showError);
  $('readLater').onclick = () => loadMessages('later').catch(showError);
  $('refreshFiles').onclick = () => refreshFiles().catch(showError);
  $('refreshTasks').onclick = () => refreshTasks().catch(showError);
  $('todoFilter').onchange = renderTodos;
  $('toggleDetails').onclick = () => {
    if (state.group) $('details').hidden = !$('details').hidden;
  };
  $('closeDetails').onclick = () => {
    $('details').hidden = true;
  };
  document.querySelectorAll('[data-tab]').forEach((node) => (node.onclick = () => setTab(node.dataset.tab)));
  document
    .querySelectorAll('[data-close]')
    .forEach((node) => (node.onclick = () => $(node.dataset.close).close()));
  $('openSidebar').onclick = () => {
    $('sidebar').classList.add('open');
    $('sidebarShade').hidden = false;
  };
  $('sidebarShade').onclick = closeSidebar;
  $('themeToggle').onclick = () => {
    const theme = document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark';
    document.documentElement.dataset.theme = theme;
    try {
      localStorage.setItem('qianyan.theme', theme);
    } catch (_) {}
  };
  try {
    document.documentElement.dataset.theme = localStorage.getItem('qianyan.theme') || 'dark';
  } catch (_) {}
  window.addEventListener('pagehide', stopStream);
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && state.user) {
      refreshGroups().catch(showError);
      if (state.group) syncAfterReconnect(state.group.id).catch(showError);
    }
  });
  setInterval(() => {
    if (state.user && !document.hidden) {
      refreshGroups().catch(showError);
      if (state.group && state.tasks.some((task) => ['QUEUED', 'RUNNING'].includes(task.status)))
        refreshTasks().catch(showError);
      if (state.group && state.files.some((file) => ['QUEUED', 'PROCESSING'].includes(file.status)))
        refreshFiles().catch(showError);
    }
  }, 8000);
  (async () => {
    try {
      state.user = await api('auth/me');
      renderIdentity();
      await refreshGroups();
      if (state.groups.length) await selectGroup(state.groups[0].id);
      else showEmpty();
    } catch (error) {
      if (!error.auth) {
        showLogin();
        $('authError').textContent = error.message;
      }
    }
  })();
})();
