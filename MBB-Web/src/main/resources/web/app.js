(function () {
    'use strict';

    const state = {
        view: 'overview',
        overview: null,
        overviewReceivedAt: 0,
        plugins: [],
        commands: [],
        polling: null,
        loading: false
    };

    const loginView = document.getElementById('loginView');
    const appView = document.getElementById('appView');
    const loginForm = document.getElementById('loginForm');
    const loginBtn = document.getElementById('loginBtn');
    const loginError = document.getElementById('loginError');
    const tokenInput = document.getElementById('tokenInput');
    const toggleToken = document.getElementById('toggleToken');
    const viewRoot = document.getElementById('viewRoot');
    const pageTitle = document.getElementById('pageTitle');
    const pageSubtitle = document.getElementById('pageSubtitle');
    const pageActions = document.getElementById('pageActions');
    const botName = document.getElementById('botName');
    const connectionBadge = document.getElementById('connectionBadge');
    const sidebar = document.getElementById('sidebar');
    const sidebarMask = document.getElementById('sidebarMask');
    const confirmModal = document.getElementById('confirmModal');
    const confirmTitle = document.getElementById('confirmTitle');
    const confirmText = document.getElementById('confirmText');
    const confirmCancel = document.getElementById('confirmCancel');
    const confirmOk = document.getElementById('confirmOk');

    let confirmResolve = null;
    let confirmDanger = true;

    function icon(name) {
        return '<svg class="mbp-i"><use href="#i-'+name+'"></use></svg>';
    }

    function escapeHtml(value) {
        return String(value == null ? '' : value)
            .replace(/&/g,'&amp;')
            .replace(/</g,'&lt;')
            .replace(/>/g,'&gt;')
            .replace(/"/g,'&quot;')
            .replace(/'/g,'&#39;');
    }

    function escapeAttr(value) {
        return escapeHtml(value).replace(/`/g,'&#96;');
    }

    function tag(text,variant) {
        return '<span class="mbp-tag '+(variant || '')+'">'+escapeHtml(text)+'</span>';
    }

    function formatDuration(millis) {
        let seconds = Math.max(0,Math.floor(Number(millis || 0) / 1000));
        const days = Math.floor(seconds / 86400);
        seconds %= 86400;
        const hours = Math.floor(seconds / 3600);
        seconds %= 3600;
        const minutes = Math.floor(seconds / 60);
        if (days > 0) return days+'天 '+hours+'小时';
        if (hours > 0) return hours+'小时 '+minutes+'分钟';
        if (minutes > 0) return minutes+'分钟 '+(seconds % 60)+'秒';
        return seconds+'秒';
    }

    function formatBytes(bytes) {
        let value = Number(bytes || 0);
        if (value < 1024) return value+' B';
        if (value < 1024 * 1024) return (value / 1024).toFixed(1)+' KB';
        if (value < 1024 * 1024 * 1024) return (value / 1024 / 1024).toFixed(1)+' MB';
        return (value / 1024 / 1024 / 1024).toFixed(2)+' GB';
    }

    function formatTime(value) {
        if (!value) return '-';
        const date = new Date(Number(value));
        if (Number.isNaN(date.getTime())) return '-';
        return date.toLocaleString('zh-CN',{hour12:false});
    }

    function permissionMeta(permission) {
        const key = String(permission || 'EVERYONE').toUpperCase();
        if (key === 'OWNER') return {label:'OWNER',cls:'danger'};
        if (key === 'BOT_ADMIN') return {label:'BOT_ADMIN',cls:'warn'};
        if (key === 'GROUP_ADMIN') return {label:'GROUP_ADMIN',cls:'info'};
        return {label:'EVERYONE',cls:''};
    }

    function showToast(message,type,timeout) {
        const wrap = document.getElementById('toastWrap');
        const node = document.createElement('div');
        node.className = 'toast '+(type || '');
        node.textContent = message == null ? '' : String(message);
        wrap.appendChild(node);
        window.setTimeout(function () {
            node.classList.add('leaving');
            window.setTimeout(function () { node.remove(); },180);
        },timeout || 3200);
    }

    function openConfirm(title,text,danger) {
        if (confirmResolve) closeConfirm(false);
        confirmTitle.textContent = title || '确认操作';
        confirmText.textContent = text || '';
        confirmOk.textContent = danger ? '确认执行' : '确认';
        confirmOk.className = 'mbp-btn '+(danger ? 'danger' : 'primary');
        confirmDanger = danger !== false;
        confirmModal.hidden = false;
        return new Promise(function (resolve) { confirmResolve = resolve; });
    }

    function closeConfirm(value) {
        confirmModal.hidden = true;
        if (confirmResolve) {
            const resolve = confirmResolve;
            confirmResolve = null;
            resolve(Boolean(value));
        }
    }

    confirmCancel.addEventListener('click',function () { closeConfirm(false); });
    confirmOk.addEventListener('click',function () { closeConfirm(true); });
    confirmModal.addEventListener('click',function (event) {
        if (event.target === confirmModal) closeConfirm(false);
    });

    async function api(path,options) {
        const settings = options || {};
        const headers = Object.assign({},settings.headers || {});
        if (settings.body !== undefined) headers['Content-Type'] = 'application/json';
        if ((settings.method || 'GET') !== 'GET') headers['X-MBB-Web'] = '1';
        let response;
        try {
            response = await fetch(path,{
                method: settings.method || 'GET',
                headers: headers,
                credentials: 'same-origin',
                body: settings.body === undefined ? undefined : JSON.stringify(settings.body)
            });
        } catch (error) {
            return {status:false,message:'无法连接 MBB-Web 服务'};
        }
        let data = null;
        try { data = await response.json(); } catch (error) { data = null; }
        if (!data) data = {status:false,message:'服务返回了无效响应'};
        data.httpStatus = response.status;
        if (response.status === 401 && path !== '/api/login') showLogin('登录已失效，请重新登录');
        return data;
    }

    function showLogin(message) {
        stopPolling();
        appView.hidden = true;
        loginView.hidden = false;
        loginError.hidden = !message;
        loginError.textContent = message || '';
        tokenInput.focus();
    }

    async function showApp() {
        loginView.hidden = true;
        appView.hidden = false;
        await switchView('overview',true);
        startPolling();
    }

    async function loadSession() {
        const result = await api('/api/session');
        if (result.status && result.data && result.data.authenticated) {
            await showApp();
        } else {
            showLogin('');
        }
    }

    loginForm.addEventListener('submit',async function (event) {
        event.preventDefault();
        const token = tokenInput.value.trim();
        if (!token) return;
        loginBtn.disabled = true;
        loginBtn.textContent = '正在验证…';
        loginError.hidden = true;
        const result = await api('/api/login',{method:'POST',body:{token:token}});
        loginBtn.disabled = false;
        loginBtn.textContent = '进入控制台';
        if (!result.status) {
            loginError.hidden = false;
            loginError.textContent = result.message || '登录失败';
            tokenInput.select();
            return;
        }
        tokenInput.value = '';
        await showApp();
    });

    toggleToken.addEventListener('click',function () {
        tokenInput.type = tokenInput.type === 'password' ? 'text' : 'password';
        tokenInput.focus();
    });

    document.getElementById('logoutBtn').addEventListener('click',async function () {
        await api('/api/logout',{method:'POST',body:{}});
        state.overview = null;
        state.plugins = [];
        state.commands = [];
        showLogin('');
    });

    document.querySelectorAll('.sidebar-item').forEach(function (button) {
        button.addEventListener('click',function () {
            switchView(button.getAttribute('data-view'),false);
            closeSidebar();
        });
    });

    function switchView(name,force) {
        if (!name) return Promise.resolve();
        state.view = name;
        document.querySelectorAll('.sidebar-item').forEach(function (button) {
            button.classList.toggle('active',button.getAttribute('data-view') === name);
        });
        return loadView(force);
    }

    async function loadView(force) {
        state.loading = true;
        setHeader();
        viewRoot.innerHTML = '<div class="loading-state">正在读取…</div>';
        if (state.view === 'overview') return loadOverview(true);
        if (state.view === 'plugins') return loadPlugins(true);
        return loadCommands(true);
    }

    function setHeader() {
        if (state.view === 'plugins') {
            pageTitle.textContent = '插件管理';
            pageSubtitle.textContent = '查看依赖与资源数量，并执行受控的启停和重载';
        } else if (state.view === 'commands') {
            pageTitle.textContent = '命令清单';
            pageSubtitle.textContent = '当前已注册聊天命令、权限、来源和用法';
        } else {
            pageTitle.textContent = '总览';
            pageSubtitle.textContent = '连接、进程、事件和插件运行概况';
        }
        pageActions.innerHTML = '';
    }

    async function loadOverview(showLoading) {
        if (showLoading) viewRoot.innerHTML = '<div class="loading-state">正在读取运行状态…</div>';
        const result = await api('/api/overview');
        state.loading = false;
        if (!result.status) {
            viewRoot.innerHTML = emptyState('alert','状态读取失败',result.message || '请稍后重试');
            return;
        }
        state.overview = result.data;
        state.overviewReceivedAt = Date.now();
        if (result.data && result.data.botName) {
            botName.textContent = result.data.botName;
            document.title = result.data.botName+' - MoBoxBot 控制台';
        }
        updateConnection(result.data.connected);
        renderOverview();
    }

    function renderOverview() {
        const data = state.overview || {};
        const metrics = data.metrics || {};
        const memoryPercent = data.memoryMax > 0 ? Math.round(data.memoryUsed / data.memoryMax * 100) : 0;
        const pluginPercent = data.pluginCount > 0 ? Math.round(data.enabledPluginCount / data.pluginCount * 100) : 0;
        const events = Number(metrics.groupMessages || 0) + Number(metrics.privateMessages || 0)
            + Number(metrics.notices || 0) + Number(metrics.requests || 0) + Number(metrics.metaEvents || 0);
        viewRoot.innerHTML = ''
            + '<div class="mbp-stats">'
            + statCard('server','OneBot 连接',data.connected ? '在线' : '离线',
                data.connected ? 'WebSocket 已连接，可接收事件' : '当前没有可用 OneBot 连接',data.connected ? 'ok' : 'danger')
            + statCard('clock','进程运行',formatDuration(data.processUptimeMillis),
                '控制台运行 '+formatDuration(data.webUptimeMillis))
            + statCard('puzzle','插件',String(data.enabledPluginCount || 0)+' / '+String(data.pluginCount || 0),
                '监听器 '+(data.listenerCount || 0)+' · 定时任务 '+(data.taskCount || 0))
            + statCard('activity','本次事件',String(events),'群聊 '+Number(metrics.groupMessages || 0)
                +' · 私聊 '+Number(metrics.privateMessages || 0))
            + '</div>'
            + '<div class="overview-grid">'
            + '<div class="mbp-card">'
            + cardHead('monitor','运行信息','来自 MoBoxBot 公共 API 和当前 JVM')
            + '<div class="info-grid">'
            + infoItem('机器人版本',data.version || '-',true)
            + infoItem('插件 API',data.apiVersion || '-',true)
            + infoItem('管理员',String(data.adminCount || 0)+' 人')
            + infoItem('Owner',String(data.ownerCount || 0)+' 人')
            + infoItem('命令',String(data.commandCount || 0)+' 条')
            + infoItem('线程',String(data.threadCount || 0)+' 个')
            + '</div></div>'
            + '<div class="mbp-card">'
            + cardHead('database','JVM 内存',formatBytes(data.memoryUsed)+' / '+formatBytes(data.memoryMax))
            + '<progress class="mbp-progress" max="100" value="'+Math.min(100,memoryPercent)+'" title="JVM 已用内存比例"></progress>'
            + '<div class="info-grid mt-14">'
            + infoItem('已提交',formatBytes(data.memoryCommitted))
            + infoItem('CPU 线程数',String(data.processors || 0))
            + infoItem('内存比例',memoryPercent+'%')
            + infoItem('插件启用率',pluginPercent+'%')
            + '</div></div>'
            + '</div>'
            + '<div class="mbp-card">'
            + cardHead('activity','事件计数','仅统计本次 MBB-Web 启动后的元数据，不保存消息正文')
            + '<div class="info-grid">'
            + infoItem('群消息',String(metrics.groupMessages || 0))
            + infoItem('私聊消息',String(metrics.privateMessages || 0))
            + infoItem('通知',String(metrics.notices || 0))
            + infoItem('请求',String(metrics.requests || 0))
            + infoItem('元事件',String(metrics.metaEvents || 0))
            + infoItem('采样时间',formatTime(data.serverTime))
            + '</div></div>'
            + recentActionsCard(data.recentActions);
    }

    function statCard(iconName,label,value,tip,variant) {
        return '<div class="mbp-stat"><div class="s-label">'+icon(iconName)+escapeHtml(label)+'</div>'
            +'<div class="s-value">'+escapeHtml(value)+'</div>'
            +'<div class="s-tip">'+(variant ? '<span class="mbp-tag '+variant+'">'+escapeHtml(variant === 'ok' ? '正常' : '异常')+'</span> ' : '')
            +escapeHtml(tip)+'</div></div>';
    }

    function cardHead(iconName,title,subtitle) {
        return '<div class="mbp-card-head"><div><div class="mbp-card-title">'+icon(iconName)
            +escapeHtml(title)+'</div><div class="mbp-card-sub">'+escapeHtml(subtitle || '')+'</div></div></div>';
    }

    function infoItem(key,value,mono) {
        return '<div class="info-item"><div class="k">'+escapeHtml(key)+'</div>'
            +'<div class="v '+(mono ? 'mono' : '')+'">'+escapeHtml(value == null ? '-' : value)+'</div></div>';
    }

    function recentActionsCard(items) {
        let body = '<div class="empty-state">'+icon('clock')+'<div>还没有网页操作记录</div></div>';
        if (items && items.length) {
            body = '<div class="activity-list">';
            items.forEach(function (item) {
                body += '<div class="activity-row">'
                    +'<div class="activity-time">'+escapeHtml(formatTime(item.createTime))+'</div>'
                    +'<div class="activity-main">'+escapeHtml(item.message || '')+'</div>'
                    +tag(item.success ? '成功' : '失败',item.success ? 'ok' : 'danger')
                    +'</div>';
            });
            body += '</div>';
        }
        return '<div class="mbp-card">'+cardHead('clock','最近网页操作','插件启停、重载和操作来源审计')+body+'</div>';
    }

    async function loadPlugins(showLoading) {
        if (showLoading) viewRoot.innerHTML = '<div class="loading-state">正在读取插件列表…</div>';
        const result = await api('/api/plugins');
        state.loading = false;
        if (!result.status) {
            viewRoot.innerHTML = emptyState('alert','插件读取失败',result.message || '请稍后重试');
            return;
        }
        state.plugins = result.data.items || [];
        renderPlugins();
    }

    function renderPlugins() {
        const enabled = state.plugins.filter(function (item) { return item.enabled; }).length;
        viewRoot.innerHTML = '<div class="mbp-card">'
            +'<div class="toolbar"><div class="search-box">'+icon('search')
            +'<input id="pluginSearch" class="mbp-input" placeholder="搜索插件名、作者或说明"></div>'
            +'<span class="toolbar-meta">启用 '+enabled+' / 共 '+state.plugins.length+' 个插件</span></div>'
            +'<div class="mbp-table-wrap"><table class="mbp-table"><thead><tr>'
            +'<th>插件</th><th>版本 / API</th><th>状态</th><th>资源</th><th>依赖</th><th>操作</th>'
            +'</tr></thead><tbody id="pluginRows"></tbody></table></div></div>';
        const tbody = document.getElementById('pluginRows');
        if (!state.plugins.length) {
            tbody.innerHTML = '<tr><td colspan="6">'+emptyState('puzzle','没有插件数据','请检查插件管理器状态')+'</td></tr>';
        } else {
            tbody.innerHTML = state.plugins.map(pluginRow).join('');
        }
        const search = document.getElementById('pluginSearch');
        search.addEventListener('input',applyPluginFilter);
        tbody.addEventListener('click',function (event) {
            const button = event.target.closest('button[data-plugin-action]');
            if (!button || button.disabled) return;
            pluginAction(button.getAttribute('data-plugin'),button.getAttribute('data-plugin-action'),button);
        });
    }

    function pluginRow(item) {
        const dependencies = [].concat(item.depend || [],item.softDepend || []);
        const dependText = dependencies.length ? dependencies.join('、') : '无';
        const provides = (item.provides || []).length ? '提供服务 '+item.provides.join('、') : '';
        const search = [item.name,item.author,item.description,dependText].join(' ').toLowerCase();
        let actions = tag('当前控制台','primary');
        if (!item.self) {
            actions = '<div class="row-actions">';
            if (item.enabled) {
                actions += '<button class="mbp-btn xs" data-plugin="'+escapeAttr(item.name)+'" data-plugin-action="reload">'+icon('refresh')+'重载</button>';
                actions += '<button class="mbp-btn xs danger" data-plugin="'+escapeAttr(item.name)+'" data-plugin-action="disable">'+icon('pause')+'停用</button>';
            } else {
                actions += '<button class="mbp-btn xs ok" data-plugin="'+escapeAttr(item.name)+'" data-plugin-action="enable">'+icon('play')+'启用</button>';
            }
            actions += '</div>';
        }
        return '<tr data-plugin-row="'+escapeAttr(search)+'">'
            +'<td><div class="cell-title">'+escapeHtml(item.name)+'</div><div class="cell-sub">'+escapeHtml(item.description || '无说明')+'</div></td>'
            +'<td><span class="mono">'+escapeHtml(item.version || '-')+'</span><div class="cell-sub">API '+escapeHtml(item.apiVersion || '-')+'</div></td>'
            +'<td>'+tag(item.enabled ? '已启用' : '已停用',item.enabled ? 'ok' : '')+'</td>'
            +'<td>监听 '+Number(item.listenerCount || 0)+'<div class="cell-sub">命令 '+Number(item.commandCount || 0)+' · 任务 '+Number(item.taskCount || 0)+'</div></td>'
            +'<td>'+escapeHtml(dependText)+(provides ? '<div class="cell-sub">'+escapeHtml(provides)+'</div>' : '')+'</td>'
            +'<td>'+actions+'</td></tr>';
    }

    function applyPluginFilter() {
        const query = document.getElementById('pluginSearch').value.trim().toLowerCase();
        document.querySelectorAll('tr[data-plugin-row]').forEach(function (row) {
            row.hidden = query.length > 0 && row.getAttribute('data-plugin-row').indexOf(query) < 0;
        });
    }

    async function pluginAction(name,action,button) {
        const labels = {enable:'启用',disable:'停用',reload:'重载'};
        if (action === 'disable' || action === 'reload') {
            const ok = await openConfirm(labels[action]+'插件',action === 'disable'
                ? '停用后，该插件注册的监听器、命令和任务会被回收。'
                : '重载会先停用再重新加载插件，短暂中断其功能。',action === 'disable');
            if (!ok) return;
        }
        if (button) button.disabled = true;
        const result = await api('/api/plugins/action',{method:'POST',body:{name:name,action:action}});
        showToast(result.message || (result.status ? '操作完成' : '操作失败'),result.status ? 'ok' : 'err',3600);
        await loadPlugins(false);
        if (state.view === 'overview') await loadOverview(false);
    }

    async function loadCommands(showLoading) {
        if (showLoading) viewRoot.innerHTML = '<div class="loading-state">正在读取命令列表…</div>';
        const result = await api('/api/commands');
        state.loading = false;
        if (!result.status) {
            viewRoot.innerHTML = emptyState('alert','命令读取失败',result.message || '请稍后重试');
            return;
        }
        state.commands = result.data.items || [];
        renderCommands();
    }

    function renderCommands() {
        viewRoot.innerHTML = '<div class="mbp-card">'
            +'<div class="toolbar"><div class="search-box">'+icon('search')
            +'<input id="commandSearch" class="mbp-input" placeholder="搜索命令、来源或说明"></div>'
            +'<span class="toolbar-meta">共 '+state.commands.length+' 条命令</span></div>'
            +'<div class="mbp-table-wrap"><table class="mbp-table"><thead><tr>'
            +'<th>命令</th><th>权限</th><th>来源</th><th>说明</th><th>用法</th>'
            +'</tr></thead><tbody id="commandRows"></tbody></table></div></div>';
        const tbody = document.getElementById('commandRows');
        if (!state.commands.length) {
            tbody.innerHTML = '<tr><td colspan="5">'+emptyState('message','没有已注册命令','插件加载后命令会出现在这里')+'</td></tr>';
        } else {
            tbody.innerHTML = state.commands.map(commandRow).join('');
        }
        document.getElementById('commandSearch').addEventListener('input',applyCommandFilter);
    }

    function commandRow(item) {
        const permission = permissionMeta(item.permission);
        const usage = (item.usages || []).length ? item.usages.join('\n') : item.name;
        const aliases = (item.aliases || []).length ? '别名 '+item.aliases.join(' / ') : '';
        const search = [item.name,item.description,item.source,usage,aliases].join(' ').toLowerCase();
        return '<tr data-command-row="'+escapeAttr(search)+'">'
            +'<td><div class="cell-title mono">'+escapeHtml(item.name)+'</div><div class="cell-sub">'+escapeHtml(aliases)+'</div></td>'
            +'<td>'+tag(permission.label,permission.cls)+'</td>'
            +'<td>'+escapeHtml(item.source || '-')+'</td>'
            +'<td>'+escapeHtml(item.description || '-')+'</td>'
            +'<td><span class="mono">'+escapeHtml(usage)+'</span></td></tr>';
    }

    function applyCommandFilter() {
        const query = document.getElementById('commandSearch').value.trim().toLowerCase();
        document.querySelectorAll('tr[data-command-row]').forEach(function (row) {
            row.hidden = query.length > 0 && row.getAttribute('data-command-row').indexOf(query) < 0;
        });
    }

    function emptyState(iconName,title,text) {
        return '<div class="empty-state">'+icon(iconName)+'<div><strong>'+escapeHtml(title)+'</strong></div>'
            +'<div>'+escapeHtml(text || '')+'</div></div>';
    }

    function updateConnection(connected) {
        connectionBadge.className = 'mbp-tag '+(connected ? 'ok' : 'danger');
        connectionBadge.innerHTML = '<span class="status-dot"></span>'+(connected ? 'OneBot 在线' : 'OneBot 离线');
    }

    function startPolling() {
        stopPolling();
        state.polling = window.setInterval(async function () {
            if (document.hidden || state.loading) return;
            if (state.view === 'overview') await loadOverview(false);
        },5000);
    }

    function stopPolling() {
        if (state.polling) window.clearInterval(state.polling);
        state.polling = null;
    }

    document.getElementById('refreshBtn').addEventListener('click',function () { loadView(false); });

    document.getElementById('mobileMenu').addEventListener('click',function () {
        sidebar.classList.add('open');
        sidebarMask.hidden = false;
    });
    sidebarMask.addEventListener('click',closeSidebar);

    function closeSidebar() {
        sidebar.classList.remove('open');
        sidebarMask.hidden = true;
    }

    document.addEventListener('keydown',function (event) {
        if (event.key === 'Escape') {
            if (!confirmModal.hidden) closeConfirm(false);
            closeSidebar();
        }
    });

    loadSession();
})();
