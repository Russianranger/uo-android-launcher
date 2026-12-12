import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'backend'))
import uo_client_runner as runner


class StartupTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        identity=patch.object(runner.client_runtime,'inspect',return_value={'runtime':runner.RUNTIME_ID})
        identity.start();self.addCleanup(identity.stop)
        root=Path(self.temp.name)
        for name in ('SESSION','PREFIX','CLIENT','LOGS'):
            path=root/name;path.mkdir()
            patcher=patch.object(runner,name,path);patcher.start();self.addCleanup(patcher.stop)
        self.request={'runtime_backend':runner.RUNTIME_ID,'mode':'client','renderer':'software','resolution':'1280x720','display_fps':60,
                      'audio':False,'client':{'self_contained':True,'executable':'TazUO.exe','settings':'settings.json','assets':'.'}}
        for name in ('system.reg','userdef.reg','user.reg'):
            (runner.PREFIX/name).write_text('WINE REGISTRY Version 2\n\n#arch=win64\n\n[Software]\n')
        (runner.CLIENT/'TazUO.exe').touch()
        (runner.CLIENT/'settings.json').write_text('{}')
        for name in ('tiledata.mul','map0.mul','cliloc.enu'):(runner.CLIENT/name).touch()

    def test_fex_removes_old_translator_and_jit_overrides(self):
        with patch.dict(runner.os.environ,{'BOX64_DYNAREC_CALLRET':'2',
                         'FEX_TSOENABLED':'0','DOTNET_EnableWriteXorExecute':'0',
                         'COMPlus_TieredCompilation':'0'}):
            for renderer in ('turnip','virgl','software'):
                supervisor=runner.Supervisor(dict(self.request,renderer=renderer))
                game=supervisor.client_environment()
                for env in (game,supervisor.setup_environment(),supervisor.dotnet_environment('check.log')):
                    self.assertFalse(any(key.startswith(('BOX64_','FEX_','COMPlus_')) for key in env))
                    self.assertNotIn('DOTNET_EnableWriteXorExecute',env)
                    self.assertNotIn('DOTNET_TieredCompilation',env)
                self.assertEqual(runner.WINE,['/opt/wine/bin/wine'])
                report=json.loads((runner.LOGS/'client-compatibility.json').read_text())
                self.assertEqual(report['runtime_backend'],'fex-arm64ec-1')

    def test_legacy_preferences_cannot_enable_fex_experiments(self):
        request=dict(self.request,cold_trace=True,client_memory_compatibility=True,managed_diagnostics=True,
                     render_trace=True,sdl_graphics_fixes=True)
        request.pop('runtime_backend')
        supervisor=runner.Supervisor(request)
        self.assertFalse(supervisor.status['managed_diagnostics'])
        supervisor.prepare_client_configuration()
        self.assertFalse(supervisor.status['render_trace']['active'])
        self.assertFalse(supervisor.request['sdl_graphics_fixes'])
        self.assertFalse(supervisor.request['cold_trace'])
        self.assertNotIn('DOTNET_STARTUP_HOOKS',supervisor.client_environment())

    def test_render_trace_only_preloads_helper_for_a_verified_patch(self):
        supervisor=runner.Supervisor(self.request)
        supervisor.root=runner.SESSION
        self.assertNotIn('DOTNET_STARTUP_HOOKS',supervisor.client_environment())
        supervisor.status['render_trace']={'active':True}
        env=supervisor.client_environment()
        self.assertEqual(env['MEMENTO_RENDER_TRACE'],'1')
        self.assertIn('render-progress.bin',env['MEMENTO_RENDER_PROGRESS'])
        self.assertEqual((runner.SESSION/'render-progress.bin').stat().st_size,1056)
        self.assertIn('Memento.RenderTrace.dll',env['DOTNET_STARTUP_HOOKS'])
        self.assertNotIn('DOTNET_STARTUP_HOOKS',supervisor.setup_environment())
        supervisor.status['managed_diagnostics']=True
        (supervisor.root/'Memento.Diagnostics.dll').touch()
        self.assertIn(';',supervisor.client_environment()['DOTNET_STARTUP_HOOKS'])
        with patch.object(runner,'prepare_render_progress',side_effect=OSError('Read-only session')):
            failed_observer=supervisor.client_environment()
        self.assertNotIn('MEMENTO_RENDER_PROGRESS',failed_observer)
        self.assertEqual(failed_observer['MEMENTO_RENDER_TRACE'],'1')

    def test_cold_launch_restores_sdl_before_game_configuration_despite_old_preference(self):
        import hashlib
        original=b'original SDL';updated=b'updated SDL'
        (runner.CLIENT/'SDL3.dll').write_bytes(updated)
        (runner.CLIENT/runner.client_graphics.BACKUP).write_bytes(original)
        request=dict(self.request,renderer='turnip',cold_trace=True,sdl_graphics_fixes=True)
        with patch.object(runner.client_graphics,'ORIGINAL_SDL',hashlib.sha256(original).hexdigest()), \
             patch.object(runner.client_graphics,'FIXED_SDL',hashlib.sha256(updated).hexdigest()):
            supervisor=runner.Supervisor(request)
            supervisor.prepare_client_configuration()
        self.assertEqual((runner.CLIENT/'SDL3.dll').read_bytes(),original)
        self.assertTrue(supervisor.status['sdl_graphics']['original_for_diagnostics'])
        self.assertEqual(supervisor.status['sdl_graphics']['action'],'restored_original')

    def test_companion_is_opt_in_per_launch_only_and_never_enters_setup_or_reports(self):
        token = "6b" * 16
        opts = dict(self.request, companion_enabled=True, companion_hz=2, companion_session=token)
        injection = dict(MEMENTO_COMPANION_FILE="D:\\untrusted", MEMENTO_COMPANION_SESSION=token,
                         MEMENTO_COMPANION_HZ="50")
        with patch.dict(runner.os.environ, injection):
            supervisor = runner.Supervisor(opts)
            supervisor.status["frame_budget"] = {"active": True}
            game = supervisor.client_environment()
            self.assertTrue(supervisor.status["companion"]["active"])
            self.assertEqual(game["MEMENTO_COMPANION_SESSION"], token)
            self.assertEqual(game["MEMENTO_COMPANION_FILE"], r"Z:\session\companion.json")
            self.assertEqual(game["MEMENTO_COMPANION_HZ"], "2")
            self.assertFalse(set(injection).intersection(supervisor.setup_environment()))
            self.assertFalse(set(injection).intersection(supervisor.dotnet_environment("test.log")))
            supervisor.update("client_running")
            for report in ("client-state.json", "client-compatibility.json"):
                self.assertNotIn(token, (runner.LOGS / report).read_text())
            for changes in ({"mode": "desktop"}, {"runtime_backend": "box64"},
                            {"companion_enabled": False}, {"companion_enabled": "yes"},
                            {"companion_session": "../bad"}, {"companion_hz": 30}):
                s = runner.Supervisor(dict(opts, **changes))
                s.status["frame_budget"] = {"active": True}
                self.assertFalse(set(injection).intersection(s.client_environment()), changes)
                self.assertFalse(s.status["companion"]["active"])
            for req in (self.request, opts):
                s = runner.Supervisor(req)
                self.assertFalse(set(injection).intersection(s.client_environment()))
                self.assertFalse(s.status["companion"]["active"])
                self.assertEqual(s.status["companion"]["requested"], req is opts)

    def test_companion_files_removed_on_shutdown(self):
        s = runner.Supervisor(self.request)
        paths = [runner.SESSION / leaf for leaf in
                 ("companion.visible", "companion.json", "companion.json.abc.tmp",
                  "companion.item.json", "companion.item.android.tmp", "companion.item.json.abc.tmp")]
        for file in paths:
            file.write_text("ephemeral")
        with patch.object(runner.subprocess, "run"):
            s.stop()
        self.assertFalse(any(p.exists() for p in paths))

    def test_frame_budget_hook_composes_only_in_client_environment(self):
        supervisor=runner.Supervisor(self.request);supervisor.root=runner.SESSION
        supervisor.status['frame_budget']={'active':True}
        env=supervisor.client_environment()
        self.assertTrue(env['DOTNET_STARTUP_HOOKS'].endswith('Memento.FrameBudget.dll'))
        self.assertNotIn('DOTNET_STARTUP_HOOKS',supervisor.setup_environment())
        supervisor.status['render_trace']={'active':True}
        supervisor.status['managed_diagnostics']=True
        (supervisor.root/'Memento.Diagnostics.dll').touch()
        hooks=supervisor.client_environment()['DOTNET_STARTUP_HOOKS'].split(';')
        self.assertEqual(len(hooks),3)
        self.assertTrue(hooks[0].endswith('Memento.FrameBudget.dll'))
        self.assertTrue(hooks[1].endswith('Memento.RenderTrace.dll'))
        self.assertTrue(hooks[2].endswith('Memento.Diagnostics.dll'))

    def test_cold_observers_are_exclusive_to_the_verified_game_environment(self):
        with patch.dict(runner.os.environ,{'MEMENTO_COLD_TRACE':'1','VK_INSTANCE_LAYERS':runner.client_cold_trace.LAYER,'VK_LAYER_PATH':'/old/layer'}):
            supervisor=runner.Supervisor(dict(self.request,cold_trace=True))
        self.assertNotIn('MEMENTO_COLD_TRACE',supervisor.client_environment())
        self.assertNotIn('VK_INSTANCE_LAYERS',supervisor.setup_environment())
        supervisor.status['cold_trace']={'active':True,'layer_path':'/session/vulkan-trace'}
        env=supervisor.client_environment()
        self.assertEqual(env['MEMENTO_COLD_TRACE'],'1')
        self.assertEqual(env['VK_INSTANCE_LAYERS'],runner.client_cold_trace.LAYER)
        self.assertEqual(env['VK_LAYER_PATH'],'/session/vulkan-trace')
        self.assertNotIn('MEMENTO_COLD_TRACE',supervisor.setup_environment())
        with self.assertRaisesRegex(ValueError,'Invalid cold-load'):runner.Supervisor(dict(self.request,cold_trace='true'))

    def test_map_cache_unstacks_before_diagnostics_and_activates_after_them(self):
        supervisor=runner.Supervisor(dict(self.request,map_metadata_cache=True,cold_trace=True))
        events=[]
        def restored_cache(*args):events.append('cache_restore');return False
        def restored_cold(*args):events.append('cold_restore');return False
        def prepared_cold(*args):events.append('cold_prepare');return {'active':False}
        def prepared_cache(*args):events.append('cache_prepare');return {'active':False,'requested':args[3]}
        with patch.object(runner.client_map_metadata,'restore',side_effect=restored_cache), \
             patch.object(runner.client_cold_trace,'restore',side_effect=restored_cold), \
             patch.object(runner.client_cold_trace,'prepare',side_effect=prepared_cold), \
             patch.object(runner.client_map_metadata,'prepare',side_effect=prepared_cache) as prepare:
            supervisor.prepare_client_configuration()
        self.assertEqual(events,['cache_restore','cold_restore','cold_prepare','cache_prepare'])
        self.assertEqual(prepare.call_args.args[3:],(True,False))
        self.assertTrue(supervisor.status['map_metadata_cache']['requested'])
        config=json.loads((runner.LOGS/'client-config.json').read_text())
        self.assertTrue(config['map_metadata_cache']['requested'])
        supervisor.client_environment()
        compatibility=json.loads((runner.LOGS/'client-compatibility.json').read_text())
        self.assertIn('map_metadata_cache',compatibility)
        with self.assertRaisesRegex(ValueError,'map metadata'):runner.Supervisor(dict(self.request,map_metadata_cache='true'))

    def test_map_cache_disabled_keeps_requested_019_diagnostics_and_uses_frame_helper(self):
        supervisor=runner.Supervisor(dict(self.request,map_metadata_cache=False,cold_trace=True))
        with patch.object(runner.client_map_metadata,'prepare',return_value={'active':False,'requested':False}) as prepare:
            supervisor.prepare_client_configuration()
        self.assertEqual(prepare.call_args.args[3],False)
        self.assertTrue(supervisor.request['cold_trace'])
        supervisor.status['frame_budget']={'active':True}
        supervisor.status['map_metadata_cache']={'active':True}
        env=supervisor.client_environment()
        self.assertEqual(env['DOTNET_STARTUP_HOOKS'].count('Memento.FrameBudget.dll'),1)
        self.assertFalse(any(key.startswith('MEMENTO_MAP') for key in env))

    def test_prefix_upgrade_repairs_once_and_failed_check_retries(self):
        marker=runner.PREFIX/'memento-prefix-ready';marker.touch() # v0.1.0 marker
        (runner.PREFIX/'system.reg').touch()
        kernel=runner.PREFIX/'drive_c/windows/system32/kernel32.dll'
        kernel.parent.mkdir(parents=True);kernel.touch()
        supervisor=runner.Supervisor(self.request);supervisor.run=Mock()
        supervisor.prepare_prefix()
        self.assertEqual(supervisor.run.call_args_list[0].args[0][-1],'-u')
        boot_env=supervisor.run.call_args_list[0].kwargs['env']
        self.assertIn('mscoree=',boot_env['WINEDLLOVERRIDES'].split(';'))
        self.assertIn('mscoree=b',supervisor.env['WINEDLLOVERRIDES'].split(';'))
        supervisor.run.reset_mock();supervisor.prepare_prefix()
        supervisor.run.assert_not_called()
        self.assertEqual(supervisor.status['prefix_update'],'reuse')
        marker.write_text('obsolete revision')
        supervisor.run.side_effect=[None,RuntimeError('Wine check failed')]
        with self.assertRaisesRegex(RuntimeError,'Wine check failed'):supervisor.prepare_prefix()
        self.assertFalse(marker.exists(),'A failed prefix check must not mark setup ready')

    def test_audio_driver_selection_covers_sdl_versions_and_renderers(self):
        for renderer in ('turnip','virgl','software'):
            for choice in (None,'wasapi','directsound'):
                request=dict(self.request,renderer=renderer)
                if choice:request['audio_driver']=choice
                with patch.dict(runner.os.environ,{'SDL_AUDIODRIVER':'dummy','SDL_AUDIO_DRIVER':'dummy'}):
                    supervisor=runner.Supervisor(request)
                env=supervisor.client_environment()
                self.assertEqual(env['SDL_AUDIODRIVER'],choice or 'wasapi')
                self.assertEqual(env['SDL_AUDIO_DRIVER'],choice or 'wasapi')
        with self.assertRaisesRegex(ValueError,'Invalid audio driver'):
            runner.Supervisor(dict(self.request,audio_driver='bad'))

    def test_stale_ready_marker_cannot_skip_damaged_registry_recovery(self):
        marker=runner.PREFIX/'memento-prefix-ready';marker.write_text(runner.PREFIX_REVISION)
        kernel=runner.PREFIX/'drive_c/windows/system32/kernel32.dll'
        kernel.parent.mkdir(parents=True);kernel.touch()
        (runner.PREFIX/'system.reg').write_bytes(b'\0'*4096)
        supervisor=runner.Supervisor(self.request)
        # Abort when actual Wine setup would run; recovery must happen first.
        def run(args,**kwargs):
            if 'wineboot' in args:raise RuntimeError('repair required')
        supervisor.run=run
        with self.assertRaisesRegex(RuntimeError,'repair required'):supervisor.prepare_prefix()
        self.assertEqual(next(runner.PREFIX.glob('.memento-registry-recovery/*/system.reg')).read_bytes(),b'\0'*4096)
        self.assertFalse(marker.exists())
        self.assertEqual(supervisor.status['prefix_update'],'repair')

    def test_setup_failure_keeps_exit_output_and_reports_log(self):
        supervisor=runner.Supervisor(self.request)
        with self.assertRaisesRegex(RuntimeError,'code 7.*client-dotnet.log'):
            supervisor.run([sys.executable,'-c','print("hostfxr failed", flush=True); raise SystemExit(7)'],
                           log='client-dotnet.log',timeout=5)
        for thread in supervisor.threads:thread.join(timeout=2)
        self.assertIn('hostfxr failed',(runner.LOGS/'client-dotnet.log').read_text())

    def test_already_exited_server_status_is_accepted_only_when_explicit(self):
        supervisor=runner.Supervisor(self.request)
        command=[sys.executable,'-c','raise SystemExit(1)']
        supervisor.run(command,accepted_codes=(0,1),timeout=5)
        with self.assertRaisesRegex(RuntimeError,'Setup exited with code 1'):
            supervisor.run(command,timeout=5)
        for thread in supervisor.threads:thread.join(timeout=2)

    def test_setup_kill_does_not_relabel_old_game_crash_as_current(self):
        for name in ('client-wine.log','client-managed.log','client-dotnet-host.log','client-compatibility.json','client-health.log'):
            (runner.LOGS/name).write_text('previous game crash')
        supervisor=runner.Supervisor(dict(self.request,client_memory_compatibility=True))
        display=Mock();display.poll.return_value=None
        killed=Mock();killed.poll.return_value=-9;killed.returncode=-9
        supervisor.spawn=Mock(side_effect=[display,killed])
        (runner.SESSION/'display.sock').touch()
        real_run=supervisor.run
        def run(args,**kwargs):
            if 'wineboot' in args:return real_run(args,**kwargs)
        supervisor.run=Mock(side_effect=run)
        with patch.object(runner.subprocess,'run'),patch.object(runner.client_presentation,'start',return_value={}),\
             patch.object(runner.client_presentation,'start_input',return_value={}):
            with self.assertRaisesRegex(RuntimeError,'SIGKILL.*before the client started'):
                supervisor.start()
        state=json.loads((runner.LOGS/'client-state.json').read_text())
        self.assertFalse(state['client_started'])
        self.assertEqual(state['setup_exit_code'],-9)
        self.assertEqual(state['setup_log'],'client-prefix.log')
        self.assertTrue(state['attempt_started_utc'].endswith('Z'))
        self.assertEqual(supervisor.spawn.call_count,2) # display and wineboot, no game
        for name in ('client-wine.log','client-managed.log','client-dotnet-host.log','client-compatibility.json','client-health.log'):
            self.assertFalse((runner.LOGS/name).exists())
            from log_retention import history
            self.assertEqual(history(runner.LOGS/name,1).read_text(),'previous game crash')

    def test_managed_hook_is_explicit_opt_in_and_game_only(self):
        with patch.dict(runner.os.environ,{'DOTNET_STARTUP_HOOKS':'inherited.dll','MEMENTO_MANAGED_LOG':'inherited.log'}):
            for option in (None, False, True):
                request=dict(self.request)
                if option is not None:request['managed_diagnostics']=option
                supervisor=runner.Supervisor(request)
                supervisor.root=runner.SESSION
                hook=supervisor.root/'Memento.Diagnostics.dll'
                hook.unlink(missing_ok=True)
                if option is True:
                    with self.assertRaisesRegex(RuntimeError,'diagnostics component is missing'):supervisor.client_environment()
                    hook.touch()
                env=supervisor.client_environment()
                if option is True:
                    self.assertTrue(env['DOTNET_STARTUP_HOOKS'].endswith('Memento.Diagnostics.dll'))
                    self.assertEqual(env['MEMENTO_MANAGED_LOG'],'Z:\\logs\\client-managed.log')
                else:
                    self.assertNotIn('DOTNET_STARTUP_HOOKS',env)
                    self.assertNotIn('MEMENTO_MANAGED_LOG',env)
                for baseline in (supervisor.env,supervisor.setup_environment(),supervisor.dotnet_environment('check.log')):
                    self.assertNotIn('DOTNET_STARTUP_HOOKS',baseline)
                report=json.loads((runner.LOGS/'client-compatibility.json').read_text())
                self.assertEqual(report['managed_diagnostics'],option is True)
        desktop=runner.Supervisor(dict(self.request,mode='desktop',managed_diagnostics=True))
        self.assertFalse(desktop.status['managed_diagnostics'])
        with self.assertRaisesRegex(ValueError,'Invalid managed diagnostics'):
            runner.Supervisor(dict(self.request,managed_diagnostics='false'))

    def test_native_crash_tail_survives_verbose_log_rotation(self):
        supervisor=runner.Supervisor(self.request)
        with self.assertRaisesRegex(RuntimeError,'code 2'):
            supervisor.run([sys.executable,'-c',
                'import sys; sys.stdout.write("x"*(9*1024*1024)); print("\\nFatal error.\\n0xC0000005",flush=True); sys.exit(2)'],
                log='client-wine.log',timeout=10)
        for thread in supervisor.threads:thread.join(timeout=2)
        current=runner.LOGS/'client-wine.log'
        self.assertIn('0xC0000005',current.read_text())
        self.assertLessEqual(current.stat().st_size,8*1024*1024)
        self.assertTrue((runner.LOGS/'client-wine.previous.log').is_file())

    def test_early_clean_client_exit_is_visible_and_host_tracing_enabled(self):
        supervisor=runner.Supervisor(self.request)
        supervisor.root=runner.SESSION
        (supervisor.root/'Memento.Diagnostics.dll').touch()
        supervisor.run=Mock()
        display=Mock();display.poll.return_value=None
        game=Mock();game.poll.return_value=0;game.pid=123
        supervisor.spawn=Mock(side_effect=[display,game])
        (runner.SESSION/'display.sock').touch()
        with patch.object(runner.subprocess,'run'),patch.object(runner.client_presentation,'start',return_value={}),\
             patch.object(runner.client_presentation,'start_input',return_value={}):
            with self.assertRaisesRegex(RuntimeError,'closed during startup'):
                supervisor.start()
        self.assertEqual(supervisor.status['exit_code'],0)
        self.assertTrue(supervisor.status['client_started'])
        env=supervisor.spawn.call_args.kwargs['env']
        self.assertIn('mscoree=b',env['WINEDLLOVERRIDES'].split(';'))
        self.assertEqual(env['DOTNET_HOST_TRACE'],'1')
        self.assertEqual(env['DOTNET_HOST_TRACEFILE'],'Z:\\logs\\client-dotnet-host.log')
        self.assertNotIn('DOTNET_STARTUP_HOOKS',env)
        self.assertNotIn('MEMENTO_MANAGED_LOG',env)
        config=json.loads((runner.CLIENT/'settings.json').read_text())
        self.assertEqual(config['ultimaonlinedirectory'],'D:\\')
        self.assertEqual(config['clientversion'],'7.0.15.1')
        self.assertEqual(config['force_driver'],1)

    def test_missing_data_stops_before_display_or_wine_and_keeps_settings(self):
        (runner.CLIENT/'tiledata.mul').unlink()
        supervisor=runner.Supervisor(self.request);supervisor.spawn=Mock()
        with self.assertRaisesRegex(ValueError,'missing: tiledata.mul'):supervisor.start()
        supervisor.spawn.assert_not_called()
        self.assertEqual((runner.CLIENT/'settings.json').read_text(),'{}')

    def test_wine_preloads_the_execmod_fallback_before_anything_else(self):
        # Android denies apps execmod, so Wine could not make ntdll's code executable
        # (Pixel 9 Pro: "failed to set 60000020 protection ... noexec filesystem?").
        backend=Path(self.temp.name)/'backend';backend.mkdir()
        with patch.object(runner,'ROOT',backend),patch.dict(runner.os.environ,{'LD_PRELOAD':'/ci/model.so'}):
            missing=runner.Supervisor(self.request)
            self.assertEqual(missing.env['LD_PRELOAD'],'/ci/model.so')
            self.assertFalse(missing.status['execmod_fallback'])
            (backend/'libmemento-execmod.so').touch()
            deployed=runner.Supervisor(self.request)
            self.assertEqual(deployed.env['LD_PRELOAD'],str(backend/'libmemento-execmod.so')+' /ci/model.so')
            self.assertTrue(deployed.status['execmod_fallback'])
            self.assertEqual(deployed.setup_environment()['LD_PRELOAD'],deployed.env['LD_PRELOAD'])
        with patch.object(runner,'ROOT',backend),patch.dict(runner.os.environ,{},clear=False):
            runner.os.environ.pop('LD_PRELOAD',None)
            self.assertEqual(runner.Supervisor(self.request).env['LD_PRELOAD'],str(backend/'libmemento-execmod.so'))

    def test_display_starts_with_a_written_cookie_and_no_xauth(self):
        # Android 16+ denies xauth's link(2) lock (Pixel 9 Pro: "error in locking authority file").
        supervisor=runner.Supervisor(self.request);supervisor.run=Mock()
        display=Mock();display.poll.return_value=None
        supervisor.spawn=Mock(return_value=display)
        (runner.SESSION/'display.sock').touch()
        def prefix():raise RuntimeError('test finished after the display')
        supervisor.prepare_prefix=prefix
        with patch.object(runner.subprocess,'run') as run,patch.object(runner.client_presentation,'start',return_value={}),\
             patch.object(runner.client_presentation,'start_input',return_value={}):
            with self.assertRaisesRegex(RuntimeError,'test finished'):supervisor.start()
        self.assertFalse([call for call in run.call_args_list if 'xauth' in str(call)])
        self.assertFalse([call for call in supervisor.run.call_args_list if 'xauth' in str(call)])
        self.assertEqual(supervisor.spawn.call_args_list[0].args[0],runner.display_command(self.request,'/session/Xauthority'))
        self.assertEqual(supervisor.env['XAUTHORITY'],'/session/Xauthority')
        data=(runner.SESSION/'Xauthority').read_bytes()
        header=b'\xff\xff\x00\x00\x00\x018\x00\x12MIT-MAGIC-COOKIE-1\x00\x10'
        self.assertEqual(data[:len(header)],header)
        self.assertEqual(len(data),len(header)+16)

    def test_display_readiness_is_published_after_presentation_and_input(self):
        supervisor=runner.Supervisor(self.request);supervisor.run=Mock()
        display=Mock();display.poll.return_value=None
        supervisor.spawn=Mock(return_value=display)
        (runner.SESSION/'display.sock').touch()
        seen=[]
        def presentation(s):
            seen.append('presentation')
            self.assertFalse(s.status['display_ready'])
            return {'presentation_active':'native_surface'}
        def controls(s):
            seen.append('input')
            self.assertFalse(s.status['display_ready'])
            self.assertEqual(s.status['presentation_active'],'native_surface')
            return {'pointer_transport':'relative_xtest'}
        def prefix():
            self.assertEqual(seen,['presentation','input'])
            # The real method marks the display ready only after these helpers.
            runner.Supervisor.prepare_prefix(supervisor)
            self.assertTrue(supervisor.status['display_ready'])
            self.assertEqual(supervisor.status['pointer_transport'],'relative_xtest')
            raise RuntimeError('test finished before client spawn')
        supervisor.prepare_prefix=prefix
        with patch.object(runner.subprocess,'run'),patch.object(runner.client_presentation,'start',side_effect=presentation),\
             patch.object(runner.client_presentation,'start_input',side_effect=controls):
            with self.assertRaisesRegex(RuntimeError,'test finished'):supervisor.start()
        self.assertEqual(supervisor.spawn.call_count,1)

    def test_dotnet_preflight_enables_builtin_loader_without_losing_renderer_overrides(self):
        for renderer,dlls in (('turnip','d3d11,dxgi=b'),('software','d3d11,dxgi=b')):
            with self.subTest(renderer=renderer):
                supervisor=runner.Supervisor(dict(self.request,renderer=renderer))
                setup=supervisor.setup_environment()
                managed=supervisor.dotnet_environment('client-dotnet-check-host.log')
                self.assertIn('mscoree=',setup['WINEDLLOVERRIDES'].split(';'))
                self.assertIn('mscoree=b',managed['WINEDLLOVERRIDES'].split(';'))
                for env in (setup,managed):self.assertIn(dlls,env['WINEDLLOVERRIDES'].split(';'))
                self.assertEqual(managed['FNA3D_FORCE_DRIVER'],'Vulkan' if renderer=='turnip' else 'OpenGL')

    def test_layout_opt_out_and_invalid_resolution_preserve_profiles(self):
        profile=runner.CLIENT/'Data/Profiles/default.json';profile.parent.mkdir(parents=True)
        profile.write_text('{"game_window_size":{"X":900,"Y":600}}')
        supervisor=runner.Supervisor(self.request)
        supervisor.prepare_client_configuration()
        self.assertEqual(json.loads(profile.read_text())['game_window_size'],{'X':900,'Y':600})
        before=(runner.CLIENT/'settings.json').read_bytes()
        supervisor.request.update(gump_space=True,resolution='800x600')
        with self.assertRaisesRegex(ValueError,'requires a 1280x720'):supervisor.prepare_client_configuration()
        self.assertEqual((runner.CLIENT/'settings.json').read_bytes(),before)

    def test_requested_layout_and_binary_report_are_in_support_diagnostics(self):
        supervisor=runner.Supervisor(dict(self.request,gump_space=True,renderer='turnip'))
        supervisor.prepare_client_configuration()
        report=json.loads((runner.LOGS/'client-config.json').read_text())
        self.assertEqual(report['layout']['world_viewport'],[1098,720])
        self.assertEqual(report['layout']['window'],[1280,720])
        self.assertEqual(report['graphics_driver'],'Vulkan')

    def test_main_keeps_failure_in_status_after_cleanup(self):
        (runner.SESSION/'request.json').write_text(json.dumps(self.request))
        with patch.object(runner.Supervisor,'start',side_effect=RuntimeError('CoreCLR startup failed')),\
             patch.object(runner.subprocess,'run'):
            with self.assertRaisesRegex(RuntimeError,'CoreCLR startup failed'):runner.main()
        for path in (runner.SESSION/'status.json',runner.LOGS/'client-state.json'):
            state=json.loads(path.read_text())
            self.assertEqual(state['phase'],'error');self.assertEqual(state['error'],'CoreCLR startup failed')
            self.assertFalse(state['display_ready'])


if __name__=='__main__':unittest.main()
