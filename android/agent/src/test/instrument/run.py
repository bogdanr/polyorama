#!/usr/bin/env python3
"""Real browser interaction checks for the instrument. Fixture only: no device or audio output.
Run with the existing Chromium installation and TMPDIR on the DATA partition.
"""
import importlib.util, os, subprocess, sys, threading, tempfile, shutil, copy
from pathlib import Path
from http.server import ThreadingHTTPServer
import fixture

HERE=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('planner',HERE.parent/'planner/run.py')
runner=importlib.util.module_from_spec(spec);spec.loader.exec_module(runner)

def main():
    server=ThreadingHTTPServer(('127.0.0.1',0),fixture.Handler)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    port=runner.free_port();profile=tempfile.mkdtemp(prefix='instrument-browser-')
    browser=subprocess.Popen([shutil.which('chromium'),'--headless=new','--no-sandbox','--no-first-run',f'--user-data-dir={profile}',f'--remote-debugging-port={port}','about:blank'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,
        env={**os.environ,'XDG_CONFIG_HOME':profile,'XDG_CACHE_HOME':profile})
    checks=0
    def check(name,expr):
        nonlocal checks
        assert expr,name
        checks+=1;print('ok',name,flush=True)
    try:
        c=runner.Cdp(port)
        for domain in ['Runtime.enable','Log.enable','Page.enable']:c.call(domain)
        for width,height in [(384,750),(750,354),(390,844),(1280,1000)]:
            c.open(f'http://127.0.0.1:{server.server_port}/instrument/',width,height,width<650)
            check('instrument boots',c.wait_for("document.querySelectorAll('.pad').length===8",10))
            check('no horizontal overflow',c.eval('document.documentElement.scrollWidth<=innerWidth'))
            check('phone pad deck fits on screen',width>1000 or c.eval("document.querySelector('#pads').getBoundingClientRect().bottom<=innerHeight"))
            check('transport and patterns fit above pad dock',width>1000 or width>height or c.eval("document.querySelector('.pattern-bank').getBoundingClientRect().bottom<=document.querySelector('.performance').getBoundingClientRect().top"))
            check('secondary controls start tucked away',c.eval("document.querySelector('#utilities').hidden"))
            c.eval("document.querySelectorAll('#parts button')[1].click()")
            check('part changes to bass',c.wait_for("document.querySelector('#parts button:nth-child(2)').classList.contains('active')",3))
            old=fixture.state['session']['parts'][1]['parameters'].get('cutoff',.8)
            c.eval("const d=document.querySelector('.dial');d.focus();d.dispatchEvent(new KeyboardEvent('keydown',{key:'ArrowDown',bubbles:true}))")
            c.pump(.3)
            check('dial keyboard changes real parameter',fixture.state['session']['parts'][1]['parameters']['cutoff']<old)
            c.eval("document.querySelectorAll('#views button')[2].click()")
            check('envelope has four draggable stages',c.wait_for("document.querySelectorAll('#soundDiagram [data-target]').length===4",3))
            check('pads remain visible in shape',width>1000 or c.eval("document.querySelector('#pads').getBoundingClientRect().bottom<=innerHeight"))
            initial=c.eval("document.querySelector('.envelope-path').getAttribute('d')")
            point=c.eval("(()=>{let n=document.querySelector('[data-target=attack]'),r=n.getBoundingClientRect();return{x:r.x+r.width/2,y:r.y+r.height/2}})()")
            c.call('Input.dispatchMouseEvent',{'type':'mousePressed','x':point['x'],'y':point['y'],'button':'left','clickCount':1})
            c.call('Input.dispatchMouseEvent',{'type':'mouseMoved','x':point['x']+30,'y':point['y'],'button':'left','buttons':1})
            check('envelope redraws during drag',c.eval("document.querySelector('.envelope-path').getAttribute('d')")!=initial)
            c.call('Input.dispatchMouseEvent',{'type':'mouseReleased','x':point['x']+30,'y':point['y'],'button':'left','clickCount':1})
            c.pump(.4)
            check('envelope edit reaches session',fixture.state['session']['parts'][1]['parameters'].get('attack',.015)>.015)
            c.eval("document.querySelectorAll('#views button')[1].click()")
            check('compose opens note matrix',c.wait_for("document.querySelectorAll('.stepgrid button').length===192",3))
            count=len(fixture.state['session']['patterns'][fixture.state['pattern']]['clips'][1]['notes'])
            c.eval("document.querySelector('.stepgrid button').click()")
            c.pump(.3)
            check('step edits musical data',len(fixture.state['session']['patterns'][fixture.state['pattern']]['clips'][1]['notes'])!=count)
            c.eval("document.querySelector('#more').click()")
            check('studio drawer opens',c.eval("!document.querySelector('#utilities').hidden"))
            c.eval("document.querySelector('#closeStudio').click()")
            check('studio drawer closes explicitly',c.eval("document.querySelector('#utilities').hidden"))
            c.eval("document.querySelector('#more').click()")
            c.eval("document.querySelector('#name').value='Browser take';document.querySelector('#save').click()")
            check('save confirms',c.wait_for("document.querySelector('#message').textContent.toLowerCase().includes('saved')",3))
            c.eval("document.querySelectorAll('#utilityviews button')[2].click()")
            check('listening view stops pad interactions',c.wait_for("document.querySelector('.performance').hidden && document.querySelector('#play').disabled",3))
            check('no browser exceptions',not [e for e in c.log if e.startswith('EXCEPTION') or e.startswith('console.error')])
        original=copy.deepcopy(fixture.state['session']['patterns'])
        for pattern in fixture.state['session']['patterns']:
            for clip in pattern['clips']:clip['notes']=[]
        c.open(f'http://127.0.0.1:{server.server_port}/instrument/',390,844,True)
        check('empty song has four designed voice portraits',c.wait_for("document.querySelectorAll('#musicScope .music-path').length===20",5))
        check('empty instrument still fits phone',c.eval("document.querySelector('#pads').getBoundingClientRect().bottom<=innerHeight"))
        fixture.state['session']['patterns']=original
        print(checks,'checks passed')
    finally:
        browser.terminate();browser.wait();server.shutdown();shutil.rmtree(profile,ignore_errors=True)

if __name__=='__main__':main()
