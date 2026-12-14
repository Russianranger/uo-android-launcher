'use strict';
// Guided Build tab. Completion comes from the native setup report, which reads the
// installed files, so checkmarks survive leaving the app or restarting it.
const buildSteps=['runtime','mono','server','client','client_runtime','dotnet'];
const buildTitles={runtime:'Install the realm runtime',mono:'Prepare the Mono compiler',server:'Pull and build the server',client:'Import your Memento client',client_runtime:'Install the client runtime',dotnet:'Prepare .NET'};
const buildOperations={mono:['prepare_runtime'],server:['pull_compile','compile_server','import_server_zip'],client:['import_client_zip'],dotnet:['prepare_dotnet']};
const expandedSteps=new Set();
let buildAutoOpened=false,userChoseTab=false;

function buildStepTitle(step){return buildTitles[step]||'Play';}
function lastBuildJob(step){
    const operations=buildOperations[step],jobs=realmState?.jobs;
    if(!operations||!Array.isArray(jobs))return null;
    for(let i=jobs.length-1;i>=0;i--)if(operations.includes(jobs[i].operation))return jobs[i];
    return null;
}
function buildStepStatus(step,setup){
    const done=setup[step]===true,job=lastBuildJob(step);
    let busy=!!job&&['queued','running'].includes(job.status);
    if(step==='runtime'&&nativeState.installing)busy=true;
    if(step==='client_runtime'&&clientState.busy&&!clientState.installed&&!clientState.alive)busy=true;
    const failure=!busy&&job?.status==='error'?(job.error||job.message||'Unknown error'):'';
    return {done,busy,error:done?'':failure,failure,job};
}
function buildStepText(step,setup,status){
    if(status.busy)return (step==='runtime'?nativeState.status:step==='client_runtime'?clientState.status:status.job?.message)||'Working…';
    if(status.error)return 'Last attempt failed: '+status.error;
    if(status.done){
        let text=step==='mono'?'Ready':'Installed';
        if(step==='server'){const build=setup.build;text=build?.revision?'Built '+build.revision.slice(0,12)+(build.ref?' · '+build.ref:''):'Built';}
        if(step==='client'){const info=setup.client_info;text=info?.executable?'Imported · '+info.executable+(info.architecture?' · '+info.architecture:''):'Imported';}
        if(step==='dotnet')text=setup.client_info?.self_contained?'Included with your client':'.NET ready';
        // The installed copy still works; say that the latest update did not apply.
        return status.failure?text+' · last update failed: '+status.failure:text;
    }
    if(step==='mono'&&!setup.runtime)return 'Waiting for step 1';
    if(step==='dotnet'&&!setup.client)return 'Waiting for step 4';
    return setup.next===step?'Next step':'Not done yet';
}
function renderBuild(){
    const setup=nativeState?.setup;
    if(!setup||typeof setup!=='object')return;
    let done=0;
    for(const step of buildSteps){
        const node=$('build-'+step),status=buildStepStatus(step,setup);
        if(!node)continue;
        if(status.done)done++;
        node.classList.toggle('done',status.done);
        node.classList.toggle('next',!status.done&&setup.next===step);
        node.classList.toggle('busy',status.busy);
        node.classList.toggle('error',!!status.error);
        const folded=status.done&&!status.busy&&!expandedSteps.has(step);
        node.classList.toggle('folded',folded);
        const toggle=node.querySelector('.step-toggle');
        toggle.hidden=!status.done||status.busy;
        toggle.textContent=folded?'Show':'Hide';
        toggle.setAttribute('aria-expanded',String(!folded));
        toggle.setAttribute('aria-label',(folded?'Show ':'Hide ')+buildStepTitle(step));
        const state=$('build-'+step+'-state'),text=buildStepText(step,setup,status);
        if(state.textContent!==text)state.textContent=text;
    }
    const ready=setup.next==='play';
    const progress=done+' of '+buildSteps.length+' steps done · '+(ready?'Your realm is ready.':'Next: '+buildStepTitle(setup.next)+'.');
    if($('build-progress').textContent!==progress)$('build-progress').textContent=progress;
    $('build-finish').classList.toggle('ready',ready);
    $('build-summary').textContent=ready?'Every step is done. Play starts your server and opens the client.':'Finish the steps above, then go back to Play. You can leave and return at any time.';
    // Show the installed build and client even while the realm runtime is closed.
    if(!realmState){
        if(setup.build?.revision)$('build-info').textContent='Built '+setup.build.revision.slice(0,12)+' · '+setup.build.ref;
        const info=setup.client_info;
        if(info?.executable)$('client-info').textContent=info.executable+' · '+info.architecture+' · '+(info.self_contained?'Bundled .NET':'.NET '+info.dotnet_version);
    }
    if(!buildAutoOpened){
        buildAutoOpened=true;
        // A new or unfinished installation opens on Build, once, unless the user already chose a tab.
        if(!ready&&!userChoseTab&&currentTab==='realm')showTab('build');
    }
}
function openBuildStep(step){
    showTab('build');
    const node=$('build-'+step);if(!node)return;
    expandedSteps.add(step);renderBuild();
    node.classList.add('attention');setTimeout(()=>node.classList.remove('attention'),4000);
    node.scrollIntoView({block:'start',behavior:'smooth'});
}
for(const step of buildSteps){
    const node=$('build-'+step);
    node.querySelector('.step-toggle').addEventListener('click',()=>{
        if(node.classList.contains('folded'))expandedSteps.add(step);else expandedSteps.delete(step);
        renderBuild();
    });
}
document.querySelectorAll('nav [data-tab]').forEach(button=>button.addEventListener('click',()=>{userChoseTab=true;}));
document.querySelectorAll('[data-open-tab]').forEach(button=>button.addEventListener('click',()=>{userChoseTab=true;showTab(button.dataset.openTab);window.scrollTo(0,0);}));
$('build-play').addEventListener('click',()=>{userChoseTab=true;showTab('realm');window.scrollTo(0,0);});
renderBuild();
