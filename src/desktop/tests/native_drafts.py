"""Real-window draft races, invoked once by NativeContext.check(index=1).

Call ``check_drafts(page, out, model_id)`` before restoring context settings.
With two arguments the current default must be the context loopback provider.
The caller owns Electron/JVM lifecycle; this module never launches either.
Only DesktopApp.request's *response delivery* is gated. Every request first
executes its original real preload IPC/JVM operation, with no fake responses.
Synthetic DataTransfer text files exercise production drop handling, not the
native file chooser or filesystem permission grants.
"""
from ipaddress import ip_address
from pathlib import Path
from urllib.parse import urlparse
from uuid import uuid4


# Keep this standalone so the gate can be checked without launching Electron.
_INSTALL_GATE = r"""() => {
    const A = window.DesktopApp;
    if (window.__nativeDraftGate) throw new Error('draft gate already installed');
    const original = A.request;
    const state = {original, calls: [], gates: [], reloads: 0};
    state.arm = (method, path) => {
        if (state.gates.some(g => !g.released)) throw new Error('unreleased draft gate');
        const gate = {method, path, entered: false, released: false};
        gate.promise = new Promise(resolve => {gate.resolve = resolve;});
        state.gates.push(gate);
    };
    state.release = () => {
        const gate = state.gates.find(g => !g.released);
        if (!gate || !gate.entered) throw new Error('draft gate not entered');
        gate.released = true;
        gate.resolve();
    };
    state.wrapper = async function(method, path, body) {
        const gate = state.gates.find(g => !g.entered && !g.released &&
            g.method === method && g.path === path);
        const record = {method, path, body: body == null ? null : JSON.parse(JSON.stringify(body))};
        if (method !== 'GET') state.calls.push(record);
        // Do the actual IPC first. Holding this promise cannot invent success.
        const result = await original.call(this, method, path, body);
        record.realReturned = true;
        if (method === 'GET' && path === '/api/state') state.reloads++;
        if (gate) {
            gate.response = result;
            gate.entered = true;
            await gate.promise;
        }
        return result;
    };
    A.request = state.wrapper;
    window.__nativeDraftGate = state;
}"""


def check_drafts(page, out, model_id=None):
    """Exercise real deletion and implicit-create draft migration; return facts.

    Requires enabled skills and memory from NativeContext's first check, and a
    qualified model backed by a loopback endpoint. Runs only when explicitly
    called; caller must restrict this to cold-start index=1. Assertions fail
    rather than silently switching model/provider or accepting a fake success.
    """
    out = Path(out)
    assert out.is_dir(), 'Caller must provide the existing screenshot directory'

    def call(method, path, body=None):
        # Deliberately bypass the response gate for backend assertions/fixtures,
        # never for production UI sends. This is still the real preload IPC.
        return page.evaluate('(p) => window.rikka.request(p.method,p.path,p.body)',
                             {'method': method, 'path': path, 'body': body})

    state = call('GET', '/api/state')
    original_default = state['settings'].get('defaultModelId', '')
    model_id = model_id or original_default
    matches = [(p, m) for p in state['providers'] for m in p.get('models', [])
               if p['id'] + ':' + m['id'] == model_id]
    assert len(matches) == 1, 'An exact qualified context loopback model is required'
    provider, model = matches[0]
    endpoint = urlparse(provider.get('baseUrl', ''))
    try:
        is_loopback = ip_address(endpoint.hostname or '').is_loopback
    except ValueError:
        is_loopback = endpoint.hostname == 'localhost'
    assert endpoint.scheme in ('http', 'https') and is_loopback, \
        'Refuse any non-loopback/paid provider'
    assert provider.get('enabled') is not False
    assert not model.get('outputModalities') or 'text' in model['outputModalities']
    skills = [x for x in state['collections'].get('skills', []) if x.get('enabled') is not False]
    memories = [x for x in state['collections'].get('memory', []) if x.get('enabled') is not False]
    assert skills and memories, 'Run after NativeContext creates skills/memory'
    skill, memory = skills[0], memories[0]
    token = 'NATIVE_DRAFT_' + uuid4().hex[:12]
    errors = []
    on_error = lambda error: errors.append(str(error))
    page.on('pageerror', on_error)
    project_ids = []
    screenshot_names = []
    installed = False
    changed_default = model_id != original_default

    def reload_ui():
        page.evaluate('() => window.DesktopApp.reload()')
        page.wait_for_selector('#message-input')

    def enter_new(label):
        project = call('POST', '/api/projects', {'name': token + '_' + label})
        project_ids.append(project['id'])
        reload_ui()
        # A project with no sessions reaches the actual new:<project> composer.
        page.click('[data-project-id="' + project['id'] + '"]')
        page.wait_for_function('(id) => window.DesktopApp.currentProject===id && '
                               'window.DesktopApp.currentSession===""', arg=project['id'])
        assert page.locator('#message-input').input_value() == ''
        return project['id']

    def open_session(sid):
        page.click('.conversation-list [data-session-id="' + sid + '"]')
        page.wait_for_function('(id) => window.DesktopApp.currentSession===id', arg=sid)
        page.wait_for_selector('#message-input')

    def choose_context(item, kind):
        page.click('[data-action="context-select"]')
        page.wait_for_selector('#desktop-dialog input[type="checkbox"]')
        # Replace rather than accumulate the old confirmed selection.
        for box in page.locator('#desktop-dialog input[type="checkbox"]').all():
            box.uncheck()
        page.locator('#desktop-dialog label').filter(
            has_text=kind + ' · ' + item['name']).locator('input[type="checkbox"]').check()
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_selector('#desktop-dialog [name="contextPreview"]')
        preview = page.locator('#desktop-dialog [name="contextPreview"]')
        text = preview.input_value()
        reviewed = call('POST', '/api/context/preview', {'contextRefs': [{'kind': kind, 'id': item['id']}]})
        assert text == reviewed['text'], 'Preview must preserve exact server-rendered quoted bytes'
        assert reviewed['items'][0]['content'] == item['content']
        assert preview.get_attribute('readonly') is not None
        assert not page.locator('#desktop-dialog [name="confirmContext"]').is_checked()
        page.check('#desktop-dialog [name="confirmContext"]')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_selector('#context-selection [data-action="context-remove"]')
        assert_context(item)
        return text

    def assert_context(item):
        chips = page.locator('#context-selection [data-action="context-remove"]')
        assert chips.count() == 1 and item['name'] in chips.inner_text()
        assert '已确认原文' in page.locator('#context-selection').inner_text()

    def drop_text(name, content):
        page.evaluate('''p => {
            const data = new DataTransfer();
            data.items.add(new File([p.content], p.name, {type: 'text/plain'}));
            document.querySelector('#message-input').dispatchEvent(
                new DragEvent('drop', {bubbles:true, cancelable:true, dataTransfer:data}));
        }''', {'name': name, 'content': content})
        page.wait_for_function('(name) => [...document.querySelectorAll("[data-remove-attachment]")]'
                               '.some(x=>x.textContent.includes(name))', arg=name)

    def arm(method, path):
        page.evaluate('(p) => window.__nativeDraftGate.arm(p.method,p.path)',
                      {'method': method, 'path': path})

    def entered():
        page.wait_for_function('() => window.__nativeDraftGate.gates.some(g=>g.entered&&!g.released)')
        return page.evaluate('''() => {
            const g=window.__nativeDraftGate.gates.find(g=>g.entered&&!g.released);
            return {method:g.method,path:g.path,response:g.response};
        }''')

    def release():
        page.evaluate('() => window.__nativeDraftGate.release()')

    def calls():
        return page.evaluate('() => window.__nativeDraftGate.calls')

    def screenshot(name):
        screenshot_names.append(name)
        page.screenshot(path=str(out / name))

    def users(sid, count):
        # The UI poll only watches its current session. Read the actual backend
        # for background completion instead of fabricating renderer state.
        # wait_for_function treats an unresolved Promise as truthy on some driver versions.
        # Await a bounded loop explicitly and return the very snapshot that satisfied it.
        saved = page.evaluate('''async p => {
            const deadline=performance.now()+20000;
            while(performance.now()<deadline){
                const s=await window.rikka.request('GET','/api/sessions/'+p.id);
                if(!s.running && s.messages.filter(m=>m.role==='user').length===p.count &&
                    s.messages.filter(m=>m.role==='assistant').length===p.count)return s;
                await new Promise(resolve=>setTimeout(resolve,40));
            }
            throw new Error('Backend draft scenario did not reach the expected terminal message count');
        }''', {'id': sid, 'count': count})
        assistant = [m for m in saved['messages'] if m['role'] == 'assistant']
        assert not saved['running'] and len(assistant) == count
        assert all(m.get('content') and m.get('status') == 'complete'
                   and not m.get('error') for m in assistant), 'Draft scenario requires successful terminal assistant output'
        return [m['content'] for m in saved['messages'] if m['role'] == 'user']

    def send():
        page.click('#message-form button[type="submit"]')

    def wait_reload_after_release(baseline):
        page.wait_for_function('(n) => window.__nativeDraftGate.reloads>n', arg=baseline)
        # Cross one browser task boundary so reload's render/finally have run.
        page.evaluate('() => new Promise(resolve => setTimeout(resolve, 0))')

    def begin_gated_send(text, project):
        page.fill('#message-input', text)
        preview = choose_context(skill, 'skills')
        arm('POST', '/api/sessions')
        send()
        create = entered()
        sid = create['response']['id']
        assert create['response']['projectId'] == project
        assert call('GET', '/api/sessions/' + sid)['messages'] == []
        assert page.evaluate('window.DesktopApp.currentSession') == ''
        return sid, preview

    def reach_message_gate(sid, edit):
        # Arm the second gate before resuming create, with no scheduling race.
        page.fill('#message-input', edit)
        page.evaluate('''sid => {
            const s=window.__nativeDraftGate;
            s.release();
            s.arm('POST','/api/sessions/'+encodeURIComponent(sid)+'/messages');
        }''', sid)
        message = entered()
        assert message['path'] == '/api/sessions/' + sid + '/messages'
        assert message['response'].get('runId'), message
        return message

    try:
        if changed_default:
            call('PATCH', '/api/settings', {'defaultModelId': model_id})
        reload_ui()
        page.evaluate(_INSTALL_GATE)
        installed = True

        # 1. Deleting an ordinary session must restore an older new:<project>
        # draft, not save the doomed session over it during reload/render.
        deletion_project = enter_new('delete')
        new_text, old_text = token + '_NEW_KEPT', token + '_OLD_DELETED'
        page.fill('#message-input', new_text)
        choose_context(skill, 'skills')
        drop_text(token + '_new.txt', token + '_NEW_ATTACHMENT')
        ordinary = call('POST', '/api/sessions', {'title': token + '_ordinary',
                        'projectId': deletion_project, 'modelId': model_id})
        reload_ui()
        open_session(ordinary['id'])
        assert page.locator('#message-input').input_value() == ''
        page.fill('#message-input', old_text)
        choose_context(memory, 'memory')
        drop_text(token + '_old.txt', token + '_OLD_ATTACHMENT')
        page.click('[data-action="more"]')
        page.wait_for_selector('#desktop-dialog [name="action"]')
        page.select_option('#desktop-dialog [name="action"]', 'delete')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_function('() => document.querySelector("#desktop-dialog h2")?.textContent==="确认操作"')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_function('() => window.DesktopApp.currentSession===""')
        page.wait_for_function('(id) => !window.DesktopApp.state.sessions.some(s=>s.id===id)',
                               arg=ordinary['id'])
        page.wait_for_selector('[data-remove-attachment]')
        assert page.locator('#message-input').input_value() == new_text
        assert_context(skill)
        attachment_chips = page.locator('[data-remove-attachment]')
        assert attachment_chips.count() == 1 and token + '_new.txt' in attachment_chips.inner_text()
        assert old_text not in page.locator('.composer-wrap').inner_text()
        assert ordinary['id'] not in [s['id'] for s in call('GET', '/api/state')['sessions']]
        assert [r['path'] for r in calls() if r['method'] == 'DELETE'] == ['/api/sessions/' + ordinary['id']]
        screenshot('draft-deleted-session-restores-new-project.png')

        # 2. Edit during BOTH the create response and message response waits.
        # Success follows the newly created session but preserves the edits.
        follow_project = enter_new('follow')
        first = token + '_FOLLOW_SENT'
        created, initial_preview = begin_gated_send(first, follow_project)
        message = reach_message_gate(created, token + '_FOLLOW_CREATE_PENDING_EDIT')
        assert message['method'] == 'POST'
        edited = token + '_FOLLOW_MESSAGE_PENDING_EDIT'
        page.fill('#message-input', edited)
        edited_preview = choose_context(memory, 'memory')
        baseline = page.evaluate('window.__nativeDraftGate.reloads')
        release()
        wait_reload_after_release(baseline)
        page.wait_for_function('(id) => window.DesktopApp.currentSession===id', arg=created)
        assert page.locator('#message-input').input_value() == edited
        assert_context(memory)
        assert users(created, 1) == [first + initial_preview]
        page.wait_for_selector('#message-form button[type="submit"]')
        send()
        assert users(created, 2) == [first + initial_preview, edited + edited_preview]
        page.wait_for_function('() => document.querySelector("#message-input")?.value===""')
        assert page.evaluate('window.DesktopApp.currentSession') == created
        assert page.locator('#context-selection [data-action="context-remove"]').count() == 0

        # 3. Navigation while the same real IPC response is held must leave the
        # newly current session untouched and migrate the source in background.
        background_project = enter_new('background')
        parking = call('POST', '/api/sessions', {'title': token + '_parking',
                       'projectId': background_project, 'modelId': model_id})
        reload_ui()  # Still on the new:<project> composer, not parking.
        assert page.evaluate('window.DesktopApp.currentSession') == ''
        background_first = token + '_BACKGROUND_SENT'
        background, background_preview = begin_gated_send(background_first, background_project)
        reach_message_gate(background, token + '_BACKGROUND_CREATE_PENDING_EDIT')
        background_edit = token + '_BACKGROUND_MESSAGE_PENDING_EDIT'
        page.fill('#message-input', background_edit)
        background_edit_preview = choose_context(memory, 'memory')
        open_session(parking['id'])
        parking_text = token + '_CURRENT_MUST_NOT_MOVE'
        page.fill('#message-input', parking_text)
        choose_context(skill, 'skills')
        baseline = page.evaluate('window.__nativeDraftGate.reloads')
        release()
        wait_reload_after_release(baseline)
        assert page.evaluate('window.DesktopApp.currentSession') == parking['id']
        assert page.locator('#message-input').input_value() == parking_text
        assert_context(skill)
        assert call('GET', '/api/sessions/' + parking['id'])['messages'] == []
        assert users(background, 1) == [background_first + background_preview]
        open_session(background)
        assert page.locator('#message-input').input_value() == background_edit
        assert_context(memory)
        screenshot('draft-background-created-restores-pending-edit.png')
        send()
        assert users(background, 2) == [background_first + background_preview,
                                        background_edit + background_edit_preview]
        page.wait_for_function('() => document.querySelector("#message-input")?.value===""')
        open_session(parking['id'])
        assert page.locator('#message-input').input_value() == parking_text
        assert_context(skill)

        recorded = calls()
        creates = [r for r in recorded if r['method'] == 'POST' and r['path'] == '/api/sessions']
        sends = [r for r in recorded if r['method'] == 'POST' and r['path'].endswith('/messages')]
        assert len(creates) == 2, creates
        assert [r['body']['projectId'] for r in creates] == [follow_project, background_project]
        assert len(sends) == 4, sends
        assert [r['path'] for r in sends] == ['/api/sessions/' + sid + '/messages'
                                             for sid in (created, created, background, background)]
        assert all(r['realReturned'] and r['body']['modelId'] == model_id for r in creates + sends)
        assert [r['body']['content'] for r in sends] == [first, edited, background_first, background_edit]
        assert all(r['body']['attachments'] == [] for r in sends)
        assert [r['body']['contextRefs'][0]['id'] for r in sends] == [skill['id'], memory['id'], skill['id'], memory['id']]
        assert all(len(r['body']['contextRefs']) == 1 for r in sends)
        assert len([s for s in call('GET', '/api/state')['sessions']
                    if s.get('projectId') == follow_project]) == 1
        assert len([s for s in call('GET', '/api/state')['sessions']
                    if s.get('projectId') == background_project]) == 2
        assert not errors, errors
        return {'realPreloadAndJvm': True, 'productionComposerAndSessionMenu': True,
                'responseGateInstrumentation': True, 'fullyUninstrumented': False,
                'gateRunsOriginalIpcBeforeHoldingResponse': True,
                'deleteRestoresNewProjectTextAttachmentAndConfirmedContext': True,
                'attachmentMethod': 'synthetic DataTransfer File text drop; no native chooser or path grant',
                'createAndMessagePendingEditsFollowCreated': True,
                'backgroundMigrationPreservesCurrent': True,
                'openCreatedRestoresEditedConfirmedContext': True,
                'followupUsesSameBackendSession': True,
                'exactRequestTargetsAndBackendUserHistory': True,
                'uiCreateCalls': len(creates), 'uiMessageCalls': len(sends),
                'backendUserMessagesPerCreatedSession': [2, 2],
                'isolatedProjectIds': project_ids, 'createdSessionIds': [created, background],
                'modelId': model_id, 'screenshots': screenshot_names,
                'deletePendingNavigationTested': False, 'coldRestartPersistenceTested': False}
    finally:
        if installed:
            page.evaluate('''() => {
                const s=window.__nativeDraftGate;
                try {
                    for (const g of s.gates) {g.released=true;g.resolve();}
                } finally {
                    window.DesktopApp.request=s.original;
                    delete window.__nativeDraftGate;
                }
            }''')
        if changed_default:
            call('PATCH', '/api/settings', {'defaultModelId': original_default})
        page.remove_listener('pageerror', on_error)
