'use strict';
const $=id=>document.getElementById(id),pending=new Map();let sequence=0,polling=false,currentTab='realm',nativeState={},clientState={},realmState=null;
const activeActions=new Set();
const readActions=new Set(['read_log','export_logs','controller_open','client_view','load_backups','load_session_backups','load_settings','settings_reset']);
function call(operation,args={}){return new Promise((resolve,reject)=>{const id=String(++sequence);pending.set(id,{resolve,reject});if(window.Memento)Memento.call(id,operation,JSON.stringify(args));else{pending.delete(id);reject(new Error('Open this screen inside UO Memento Mobile.'));}});}
window.nativeReply=(id,value)=>{const p=pending.get(id);if(!p)return;pending.delete(id);value.ok?p.resolve(value.result):p.reject(new Error(value.error));};
function notice(text,error=false){$('notice').textContent=text;$('notice').classList.toggle('error',error);}
const shortcutLabels=Array.from({length:12},(_,i)=>{
    const label=document.createElement('label'),input=document.createElement('input');
    label.textContent='F'+(i+1);
    input.type='text';input.id='companion-f'+(i+1);input.maxLength=22;
    input.autocomplete='off';input.spellcheck=false;input.setAttribute('aria-describedby','companion-label-help');
    input.addEventListener('input',saveOptions);
    label.appendChild(input);$('companion-labels').appendChild(label);
    return input;
});
function shortcutLabel(value){
    if(typeof value!=='string')return '';
    // A restored label must stay plain text and cannot reorder the key name.
    return Array.from(value.replace(/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g,'').trim()).slice(0,22).join('');
}
function companionOptions(){
    return {
        companion_enabled:$('companion-enabled').checked,
        companion_page:$('companion-page').value,
        companion_vitals:$('companion-vitals').checked,
        companion_hz:Number($('companion-hz').value),
        companion_labels:shortcutLabels.map(input=>shortcutLabel(input.value))
    };
}
function renderCompanion(){
    const enabled=$('companion-enabled').checked;
    $('companion-fields').hidden=!enabled;
    for(const id of ['companion-page','companion-vitals','companion-hz'])$(id).disabled=!enabled;
    for(const input of shortcutLabels)input.disabled=!enabled;
    const status=$('companion-status'),last=clientState.launch?.companion;
    let message='';
    if(enabled&&!$('frame-budget').checked)message='Turn on Smooth world loading below and restart the client to use the second screen.';
    else if(enabled&&last?.requested)message=last.active?'The last launch enabled the companion data feed.':'The companion data feed was unavailable on the last launch.';
    status.hidden=!message;
    status.classList.toggle('not-exported',!$('frame-budget').checked||!last?.active);
    if(status.textContent!==message)status.textContent=message;
}
function applyCompanionOptions(value){
    // An older session backup never opted in, even if the current session did.
    $('companion-enabled').checked=value?.companion_enabled===true;
    const page=$('companion-page');
    page.value=[...page.options].some(option=>option.value===value?.companion_page)?value.companion_page:'map';
    $('companion-vitals').checked=value?.companion_vitals!==false;
    $('companion-hz').value=value?.companion_hz===2?'2':'5';
    const labels=Array.isArray(value?.companion_labels)?value.companion_labels:[];
    shortcutLabels.forEach((input,i)=>input.value=shortcutLabel(labels[i]));
    renderCompanion();
}
function options(mode='client'){return{...companionOptions(),runtime_backend:'fex-arm64ec-1',pacing_revision:1,mode,renderer:$('renderer').value,resolution:$('resolution').value,presentation_mode:$('presentation').value,dirty_regions:$('dirty-regions').checked,display_fps:Number($('fps').value),audio:$('audio').checked,smooth_audio:$('smooth-audio').checked,music_cache:$('music-cache').checked,frame_budget:$('frame-budget').checked,map_metadata_cache:$('map-metadata-cache').checked,audio_driver:$('audio-driver').value,proot_acceleration:$('client-acceleration').checked,gump_space:$('gump-space').checked,managed_diagnostics:$('managed-diagnostics').checked,render_trace:$('render-trace').checked,sdl_graphics_fixes:$('sdl-graphics-fixes').checked,cold_trace:$('cold-trace').checked,mali_angle:$('mali-angle').checked,turnip_present:$('turnip-present').checked,capture_on_change:$('capture-on-change').checked};}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');if(['wasapi','directsound'].includes(v.audio_driver))$('audio-driver').value=v.audio_driver;$('client-acceleration').checked=v.proot_acceleration!==false;$('music-cache').checked=v.music_cache!==false;$('frame-budget').checked=v.frame_budget!==false;$('map-metadata-cache').checked=v.map_metadata_cache!==false;$('smooth-audio').checked=v.smooth_audio!==false;$('dirty-regions').checked=v.dirty_regions!==false;$('capture-on-change').checked=v.capture_on_change!==false;}catch(_){}
function saveOptions(){localStorage.setItem('launch',JSON.stringify(options()));}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');for(const [key,id]of[['renderer','renderer'],['resolution','resolution'],['presentation_mode','presentation'],['display_fps','fps']])if(v[key]&&(key!=='renderer'||v.runtime_backend==='fex-arm64ec-1')&&(key!=='display_fps'||v.pacing_revision===1))$(id).value=v[key];if(typeof v.audio==='boolean')$('audio').checked=v.audio;}catch(_){}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');$('gump-space').checked=$('resolution').value==='1280x720'&&v.gump_space!==false;}catch(_){}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');$('render-trace').checked=v.runtime_backend==='fex-arm64ec-1'&&v.render_trace===true;}catch(_){}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');$('managed-diagnostics').checked=v.runtime_backend==='fex-arm64ec-1'&&v.managed_diagnostics===true;}catch(_){}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');$('sdl-graphics-fixes').checked=v.runtime_backend==='fex-arm64ec-1'&&v.sdl_graphics_fixes===true;}catch(_){}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');$('cold-trace').checked=v.runtime_backend==='fex-arm64ec-1'&&v.cold_trace===true;}catch(_){}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');$('mali-angle').checked=v.mali_angle===true;}catch(_){}
try{const v=JSON.parse(localStorage.getItem('launch')||'{}');$('turnip-present').checked=v.turnip_present===true;}catch(_){}
try{applyCompanionOptions(JSON.parse(localStorage.getItem('launch')||'{}'));}catch(_){applyCompanionOptions({});}
for(const id of ['companion-enabled','companion-page','companion-vitals','companion-hz']){
    $(id).addEventListener('change',()=>{renderCompanion();saveOptions();});
}
$('frame-budget').addEventListener('change',renderCompanion);
$('gump-space').addEventListener('change',()=>{if($('gump-space').checked)$('resolution').value='1280x720';saveOptions();});
$('resolution').addEventListener('change',()=>{if($('resolution').value!=='1280x720')$('gump-space').checked=false;saveOptions();});
for(const id of['renderer','presentation','dirty-regions','capture-on-change','fps','audio','audio-driver','smooth-audio','client-acceleration','frame-budget','map-metadata-cache','music-cache','sdl-graphics-fixes','render-trace','managed-diagnostics','cold-trace'])$(id).addEventListener('change',saveOptions);
$('mali-angle').addEventListener('change',()=>{if($('mali-angle').checked)$('renderer').value='virgl';saveOptions();renderGraphicsOptions();});
$('turnip-present').addEventListener('change',()=>{saveOptions();renderGraphicsOptions();});
$('renderer').addEventListener('change',()=>renderGraphicsOptions());
function renderGraphicsOptions(){
    // Turnip needs an Adreno GPU. Phones without one start on VirGL and may opt into ANGLE.
    const gpu=clientState.gpu;if(!gpu)return;
    const turnip=$('renderer').querySelector('option[value="turnip"]');
    turnip.disabled=!gpu.adreno;
    turnip.textContent=gpu.adreno?'Turnip 26 · Vulkan · Adreno':'Turnip 26 · Vulkan · needs an Adreno GPU';
    if(!gpu.adreno&&$('renderer').value==='turnip'){
        $('renderer').value='virgl';saveOptions();
        notice('This phone has no Adreno GPU for Turnip, so graphics switched to VirGL. Experimental Mali support is in Client options.');
    }
    // Adreno phones may opt into the asynchronous Turnip presenter.
    $('turnip-options').hidden=gpu.adreno!==true;
    if(gpu.adreno===true){
        const report=clientState.launch&&clientState.launch.turnip_present;
        let status=$('turnip-present').checked&&$('renderer').value!=='turnip'?'Applies only to Turnip graphics.':'';
        if(!status&&report&&typeof report.active==='boolean')
            status=report.active?'Last launch: faster frame delivery on.':report.requested&&report.reason?'Last launch: off. '+report.reason+'.':'Last launch: the driver’s own frame delivery.';
        if($('turnip-present-status').textContent!==status)$('turnip-present-status').textContent=status;
    }
    const offered=!gpu.adreno&&gpu.angle===true;
    $('mali-options').hidden=!offered;
    if(!offered)return;
    const last=clientState.launch,virgl=$('renderer').value==='virgl';
    let message=$('mali-angle').checked&&!virgl?'Applies only to VirGL graphics.':'';
    if(!message&&last&&typeof last.mali_angle==='boolean')message=last.mali_angle?'Last launch: VirGL through ANGLE.':'Last launch: VirGL with the phone’s OpenGL ES driver.';
    if($('mali-status').textContent!==message)$('mali-status').textContent=message;
}
function showTab(tab){currentTab=tab;document.body.dataset.scene=tab;document.querySelectorAll('.tab').forEach(t=>t.classList.toggle('active',t.id===tab));document.querySelectorAll('[data-tab]').forEach(b=>{b.classList.toggle('selected',b.dataset.tab===tab);b.setAttribute('aria-pressed',String(b.dataset.tab===tab));});if(tab==='saves'&&typeof loadBackups==='function')loadBackups().catch(e=>notice(e.message,true));if(tab==='journal'&&typeof loadSessionBackups==='function')loadSessionBackups().catch(e=>notice(e.message,true));}
document.querySelectorAll('[data-tab]').forEach(button=>button.addEventListener('click',()=>{showTab(button.dataset.tab);if(currentTab==='journal')readLog().catch(e=>notice(e.message,true));}));
function activeJob(){return realmState?.jobs?.find(j=>['queued','running'].includes(j.status));}
function busy(){return activeActions.size>0||nativeState.session_busy||nativeState.installing||clientState.busy||!!activeJob();}
function updateControls(){
    const locked=busy();$('launch-panel').setAttribute('aria-busy',String(!!locked));
    for(const button of document.querySelectorAll('[data-action]')){
        const action=button.dataset.action;let disabled=!readActions.has(action)&&locked;
        if(action==='client_view')disabled=!clientState.display_ready;
        if(action==='client_stop')disabled=disabled||!clientState.alive;
        if(action==='server_start')disabled=disabled||realmState?.ready===true;
        if(['server_save','server_stop'].includes(action))disabled=disabled||!realmState?.running;
        if(action==='runtime_stop')disabled=disabled||!nativeState.alive;
        if(action==='session_close')disabled=disabled||nativeState.session_closing||!(nativeState.alive||clientState.alive);
        if(action==='session_cancel'){button.hidden=!nativeState.session_cancellable;disabled=!nativeState.session_cancellable||nativeState.session_closing;}
        if(action==='backup_world')disabled=disabled||realmState?.running===true;
        button.disabled=!!disabled;
    }
    for(const button of document.querySelectorAll('[data-pick]'))button.disabled=!!locked;
    if(typeof managementControls==='function')managementControls(locked);
    if(typeof setupSessionControls==='function')setupSessionControls(locked);
}
function setupStepForError(message){
    if(/required \.NET/i.test(message))return 'dotnet';
    if(/client runtime|FEX runtime/i.test(message))return 'client_runtime';
    if(/Memento client/i.test(message))return 'client';
    if(/Mono compiler/i.test(message))return 'mono';
    if(/pull & build|update the world|compile the server/i.test(message))return 'server';
    if(/realm runtime first/i.test(message))return 'runtime';
    return null;
}
function showSetupForError(message){
    // Point a failed prerequisite at its Build step.
    const step=setupStepForError(message);
    if(step&&typeof openBuildStep==='function')openBuildStep(step);
}
function badge(id,text,ready,starting=false){const node=$(id);node.textContent=text;node.classList.toggle('online',!!ready);node.classList.toggle('starting',!!starting);}

async function exportFile(path){await call('export',{path});notice('File exported outside the app.');if(typeof loadBackups==='function')await loadBackups();if(typeof loadSessionBackups==='function')await loadSessionBackups();}
async function readLog(){const r=await call('logs',{name:$('log-name').value});const selected=$('log-name').value;$('log-name').replaceChildren();for(const name of r.names){const o=document.createElement('option');o.textContent=name;$('log-name').append(o);}if(r.names.includes(selected))$('log-name').value=selected;$('log-text').textContent=r.text||'No log output yet.';}
async function action(name){
    if(typeof managementActions!=='undefined'&&managementActions.has(name))return managementAction(name);
    if(typeof setupSessionActions!=='undefined'&&setupSessionActions.has(name))return setupSessionAction(name);
    if(name==='read_log')return readLog();
    if(name==='export_logs'){const result=await call(name);return exportFile(result.file);}
    const args=['session_play','client_start'].includes(name)?options():name==='desktop'?options('desktop'):{};
    if(name==='session_play'||name==='server_start'){const message=name==='session_play'?'Opening your runtime, server and client…':'Opening runtime and starting server…';notice(message);$('session-status').textContent=message;}
    const result=await call(name==='desktop'?'client_start':name,args);
    if(result&&result.id)notice('Task started. Progress appears in the quest journal.');else notice(result.message||result.status||'Ready.');
    if(name==='client_start'||name==='desktop'){
        let ready=false;for(let i=0;i<360;i++){await new Promise(r=>setTimeout(r,500));const state=await call('client_native_state');if(state.launch?.error)throw new Error(state.launch.error);if(state.display_ready){await call('client_view');ready=true;break;}if(!state.alive)throw new Error('Client stopped. Open the Journal for logs.');}
        if(!ready)throw new Error('Client is still preparing. Check the Journal, then use Return to client when ready.');
    }
    await refresh();
}
document.querySelectorAll('[data-action]').forEach(button=>button.addEventListener('click',async()=>{
    const mutates=!readActions.has(button.dataset.action);if(mutates&&busy()&&button.dataset.action!=='session_cancel')return;
    if(mutates)activeActions.add(button);button.disabled=true;updateControls();
    try{await action(button.dataset.action);}catch(e){notice(e.message,!/Launch cancelled/i.test(e.message));showSetupForError(e.message);}finally{activeActions.delete(button);updateControls();}
}));
document.querySelectorAll('[data-pick]').forEach(button=>button.addEventListener('click',async()=>{
    if(busy())return;
    activeActions.add(button);updateControls();try{const r=await call('pick',{kind:button.dataset.pick});if(button.dataset.pick==='world')showRestorePreview(r);else if(button.dataset.pick==='session')showSessionRestorePreview(r);else notice(r.message||'Import queued. Watch the quest journal.');await refresh();}catch(e){notice(e.message,true);showSetupForError(e.message);}finally{activeActions.delete(button);updateControls();}
}));
const seenErrors=new Set();
async function refresh(){
    if(polling||document.hidden)return;polling=true;
    try{
        [nativeState,clientState]=await Promise.all([call('native_state'),call('client_native_state')]);
        $('runtime-status').textContent=nativeState.status;$('storage').textContent=(nativeState.free_bytes/1073741824).toFixed(1)+' GB free';
        if(nativeState.version)$('app-version').textContent=nativeState.version;
        badge('runtime-badge',nativeState.installing?'RUNTIME INSTALLING':nativeState.alive?'RUNTIME READY':'RUNTIME OFF',nativeState.alive,nativeState.installing);
        badge('client-badge',clientState.display_ready?'CLIENT READY':clientState.alive?'CLIENT STARTING':'CLIENT OFF',clientState.display_ready,clientState.alive&&!clientState.display_ready);
        $('client-status').textContent=clientState.launch?.error||(clientState.alive?(clientState.launch?.phase||clientState.status):clientState.status);
        renderCompanion();
        if(typeof renderGraphicsOptions==='function')renderGraphicsOptions();
        const frame=clientState.launch?.frame_budget;
        $('frame-budget-status').textContent=frame?(frame.active?'World loading pacing active (last launch).':frame.action==='unchanged_unrecognized_client'?'This client version was left as imported.':'Original world loading behavior (last launch).'):'';
        const mapMetadata=clientState.launch?.map_metadata_cache;
        $('map-metadata-status').textContent=!mapMetadata?'':mapMetadata.active?'Last launch: map metadata reused during each chunk load.':mapMetadata.requested?'Last launch: faster map loading unavailable for this client.':'Last launch: original map metadata checks.';
        const music=clientState.launch?.music_cache;
        $('music-cache-status').textContent=!music?'':music.active?'Last launch: music folder cache active.':music.requested?'Last launch: music cache unavailable for this client build.':'Last launch: original music loader active.';
        const trace=clientState.launch?.render_trace;
        $('render-trace-status').textContent=!trace?'':trace.active?'Last launch: render crash tracing active.':trace.action==='restored_original'?'Last launch: original client DLL restored.':trace.requested?'Last launch: tracing unavailable for this client build.':'Last launch: render tracing off.';
        const graphics=clientState.launch?.sdl_graphics;
        $('sdl-graphics-status').textContent=!graphics?'':graphics.original_for_diagnostics?'Last launch: original graphics library for cold-load timing.':graphics.active_version==='3.4.16'?'Last launch: SDL 3.4.16 active.':graphics.action==='restored_original'?'Last launch: original graphics library restored.':graphics.action==='unchanged_unrecognized_libraries'?'Last launch: this client’s graphics libraries were left as imported.':'Last launch: original graphics library active.';
        if(nativeState.alive){
            const state=await call('state');realmState=state;badge('server-badge',state.ready?'SERVER ONLINE':state.running?'SERVER STARTING':'SERVER OFFLINE',state.ready,state.running&&!state.ready);
            if(state.build)$('build-info').textContent='Built '+state.build.revision.slice(0,12)+' · '+state.build.ref;
            if(state.client)$('client-info').textContent=state.client.executable+' · '+state.client.architecture+' · '+(state.client.self_contained?'Bundled .NET':'.NET '+state.client.dotnet_version);
            $('tasks').replaceChildren();
            for(const job of state.jobs.slice().reverse()){
                const row=document.createElement('div');row.className='task '+job.status;row.textContent=job.status.toUpperCase()+' · '+job.message;$('tasks').append(row);
                if(job.status==='error'&&!seenErrors.has(job.id)){seenErrors.add(job.id);notice(job.error,true);}
            }
            if(!state.jobs.length)$('tasks').textContent='No tasks yet.';
        }else{realmState=null;badge('server-badge','SERVER OFFLINE',false);}
        if(typeof renderServerSource==='function')renderServerSource(realmState?.server_source);
        if(typeof renderBuild==='function')renderBuild();
        if(currentTab==='saves'&&typeof loadBackups==='function')await loadBackups();
        if(nativeState.session_busy)$('session-status').textContent=nativeState.session_status||'Preparing your session…';
        else if(activeJob())$('session-status').textContent=activeJob().message;
        else if(!activeActions.size)$('session-status').textContent=clientState.display_ready?'Client ready · return to your adventure.':realmState?.ready?'Server online · Play opens your client.':nativeState.setup&&nativeState.setup.next!=='play'?'Finish setup in Build · next: '+(typeof buildStepTitle==='function'?buildStepTitle(nativeState.setup.next):nativeState.setup.next)+'.':!nativeState.installed?'Open Build to install your runtime.':!clientState.installed?'Open Build to install your client runtime.':'Ready when you are. Play opens your runtime, server and client.';
        const seconds=nativeState.session_busy?nativeState.session_seconds:activeJob()?Math.max(0,Math.floor(Date.now()/1000-(activeJob().started_at||Date.now()/1000))):0;
        $('session-elapsed').textContent=seconds?'Elapsed '+Math.floor(seconds/60)+'m '+seconds%60+'s':'';
        if(typeof restoreProgress==='function')restoreProgress();
        if(typeof sessionRestoreProgress==='function')sessionRestoreProgress();
        updateControls();
    }catch(e){notice(e.message,true);}finally{polling=false;}

}
setInterval(refresh,2000);refresh();
