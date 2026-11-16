#!/usr/bin/env python3
"""Projector matching browser flows. Use the same DATA-backed environment as check.sh."""
import copy, json, os, shutil, sys, urllib.parse
sys.path.insert(0, os.path.dirname(__file__))
import run as web
import mockunit


def main():
    port = web.planner_run.free_port()
    mockunit.start(port)
    room = copy.deepcopy(mockunit.ROOM)
    for n in (3, 4):
        p = dict(room['projectors'][0], unit_id=f'u{n}', number=n, name=f'Projector {n}', surface='back')
        room['projectors'].append(p)
    mockunit.Unit.state['/api/room'] = room
    markers = [dict(id=f'm{i}', name=name, model='hy300', color=color, x=250, y=200, height=100, yaw=yaw, pitch=0)
               for i, (name,color,yaw) in enumerate([('N','#3FD8E8',90),('S','#FF5CA8',-90),('W','#A6E86B',180)])]
    doc = dict(format='polyorama.room3d',version=2,name='Matching test',room=dict(height=250,corners=[dict(x=0,y=0),dict(x=500,y=0),dict(x=500,y=400),dict(x=0,y=400)]), projectors=markers,sensors=[])
    mockunit.Unit.state['/api/room/plan'] = dict(rev=1,doc=doc,room='main')
    base = web.serve_ui(f'http://127.0.0.1:{port}')
    proc,c,profile = web.browser()
    fails = 0
    def check(name, cond):
        nonlocal fails
        print(('ok  ' if cond else 'FAIL ') + name, flush=True)
        fails += not bool(cond)
    def js(expr):
        return c.eval(expr)
    def button(row, text):
        js(f"[...document.querySelectorAll('.matchrow')[{row}].querySelectorAll('button')].find(b=>b.textContent.trim()==={json.dumps(text)})?.click()")
        c.pump(.2)
    def choose(row, value):
        js(f"{{const s=document.querySelectorAll('.matchrow select')[{row}];s.value={json.dumps(value)};s.dispatchEvent(new Event('change',{{bubbles:true}}))}}")
        c.pump(.2)
    def snapshot():
        return js('JSON.stringify(window.__planner.doc())')
    try:
        c.open(base+'/planner/index.html',1280,1000)
        check('matching loads four real projectors and three unlinked markers',c.wait_for("window.__plannerReady && document.querySelectorAll('.matchrow select').length === 4",20))
        c.pump(1.6)
        before = snapshot()
        check('opening plan sends no writes or identify',not mockunit.Unit.requests)
        js("[...document.querySelectorAll('.top button')].find(b=>b.textContent.trim()==='Prepare detailed layout').click()")
        c.pump(.5)
        check('Apply dialog never guesses identity by list order',js("[...document.querySelectorAll('.modal .matchrow select')].every(s=>!s.value) && window.__planner.doc().projectors.every(p=>!p.unit)"))
        js("document.querySelector('.modal header button').click()")
        js("document.querySelector('.matchpanel summary').click()")
        c.pump(.2)
        check('unassigned and not-placed statuses are explicit',js("document.querySelector('.matchpanel').innerText.includes('Unassigned') && document.querySelectorAll('.matchrow')[3].innerText.includes('Not placed in physical plan')"))
        choose(2,'m0'); button(2,'Match marker')
        check('explicit match uses selected real unit id',js("window.__planner.doc().projectors[0].unit === 'u3'"))
        after = json.loads(snapshot()); old = json.loads(before)
        after['projectors'][0].pop('unit')
        check('matching preserves all authored data and geometry',after == old)
        check('2D presentation uses real number name and magenta',js("window.__planner.plan.st.doc.projectors[0].name === '#3 Projector 3' && window.__planner.plan.st.doc.projectors[0].color === '#FF5CA8'"))
        check('3D uses the same real identity tag',js("window.__planner.scene.st.doc.projectors[0].name === '#3 Projector 3' && window.__planner.scene.mountG.children.some(x=>x.isSprite && x.userData.device?.id === 'm0')"))
        check('linked inspector color is not independently editable',js("document.querySelector('.insp input[type=color]')?.disabled"))
        c.pump(1.6)
        check('matching writes only revision checked plan',all('/api/room/plan' in p and 'stage' not in body and 'rev' in body for p,body,_ in mockunit.Unit.requests))
        choose(3,'m0'); button(3,'Match marker')
        check('reassignment asks before changing a link',js("!!document.querySelector('.matchconfirm') && window.__planner.doc().projectors[0].unit === 'u3'"))
        button(3,'Move link')
        check('reassignment keeps exactly one identity link',js("window.__planner.doc().projectors[0].unit === 'u4' && window.__planner.doc().projectors.filter(p=>p.unit==='u4').length === 1"))
        button(3,'Identify')
        check('identify targets only chosen real projector',any(urllib.parse.parse_qs(urllib.parse.urlsplit(p).query).get('target')==['unit:u4'] for p,_,_ in mockunit.Unit.requests))
        js("document.querySelector('button[title^=Undo]').click()")
        c.pump(.3)
        check('Undo restores previous match',js("window.__planner.doc().projectors[0].unit === 'u3'"))
        mockunit.Unit.member_names['u3'] = 'Reading projector'
        js("document.dispatchEvent(new Event('visibilitychange'))")
        check('rename refreshes linked identity',c.wait_for("window.__planner.plan.st.doc.projectors[0].name === '#3 Reading projector'",8))
        c.pump(1.5)
        count=len(mockunit.Unit.requests)
        js("document.dispatchEvent(new Event('visibilitychange'))")
        c.pump(1.5)
        check('identity refresh creates no plan writes',len(mockunit.Unit.requests)==count)
        button(0,'＋ Add to physical plan')
        check('adding starts explicit position selection',js("window.__planner.plan.st.tool === 'projector-place'"))
        js("dispatchEvent(new KeyboardEvent('keydown',{key:'Escape'}))")
        c.pump(.2)
        check('cancel placement adds nothing',js("window.__planner.doc().projectors.length === 3"))
        button(0,'＋ Add to physical plan')
        pt=js("(()=>{const r=document.querySelector('.plan canvas').getBoundingClientRect();return {x:r.left+r.width/2+80,y:r.top+r.height/2+60}})()")
        if pt:
            for typ in ('mousePressed','mouseReleased'):
                c.call('Input.dispatchMouseEvent',dict(type=typ,x=pt['x'],y=pt['y'],button='left',clickCount=1))
        c.pump(.5)
        check('tap places one linked marker without moving others',js("window.__planner.doc().projectors.length === 4 && window.__planner.doc().projectors[3].unit === 'u1' && window.__planner.doc().projectors[0].x === 250"))
        # A plan saved from elsewhere meanwhile (409): nobody is asked whose copy wins (it was a "Changed
        # elsewhere" notice with two buttons); a change made by hand a moment ago is saved over it.
        original_post=mockunit.Unit.do_POST
        rejected=[]
        def reject_plan(self):
            if '/api/room/plan' in self.path and not rejected:
                rejected.append(1)
                self.rfile.read(int(self.headers.get('Content-Length') or 0))
                return self._json(mockunit.Unit.state['/api/room/plan'],409)
            return original_post(self)
        mockunit.Unit.do_POST=reject_plan
        choose(1,'m1'); button(1,'Match marker')
        check('a save that meets a newer plan asks nothing and goes through',c.wait_for("document.querySelector('.syncchip.saved') && !document.querySelector('.conflict')",8) and bool(rejected))
        mockunit.Unit.do_POST=original_post
        c.pump(.5)
        # Embedded editor: both directions share selection, including refreshed identity data.
        c.open(base+'/#/room/setup?view=physical&unit=u3',1280,1000)
        check('shell opens linked marker for its selected real unit',c.wait_for("(()=>{const w=document.querySelector('.plannerwrap iframe')?.contentWindow;return w?.__planner?.selected()?.id==='m0'})()",15))
        web.frame_eval(c,"window.__planner.select({type:'projector',id:'m1'})")
        c.pump(.3)
        web.frame_eval(c,"window.__planner.select({type:'projector',id:'m0'})")
        c.pump(.3)
        check('linked marker selects the matching shell unit',js("document.querySelector('.setupprojector.on')?.textContent.includes('Reading projector')"))
        js("document.querySelectorAll('.setupprojector')[1].click()")
        c.pump(.4)
        check('unplaced unit never highlights another projector marker',web.frame_eval(c,"window.__planner.selected() === null"))
        js("document.querySelectorAll('.setupprojector')[2].click()")
        c.pump(.4)
        check('switching back restores the correct linked marker',web.frame_eval(c,"window.__planner.selected()?.id === 'm0'"))
        c.open(base+'/planner/index.html',1280,1000)
        c.wait_for("window.__plannerReady && document.querySelectorAll('.matchrow select').length === 4",15)
        js("document.querySelector('.matchpanel summary').click()")
        c.pump(.3)
        # Offline cannot claim a successful matching save.
        web.POLY_MOD.Dev.proxy=None
        js("document.dispatchEvent(new Event('visibilitychange'))")
        check('offline identities are marked stale and matching is disabled',c.wait_for("document.querySelector('.matchpanel').innerText.includes('last known identities') && [...document.querySelectorAll('.matchrow select')].every(s=>s.disabled)",8))
        for width,height,mobile in [(390,844,True),(1280,1000,False)]:
            c.call('Emulation.setDeviceMetricsOverride',dict(width=width,height=height,deviceScaleFactor=1,mobile=mobile))
            c.pump(.4)
            check(f'matching fits viewport at {width}px',js('document.documentElement.scrollWidth <= innerWidth+1'))
            out=os.environ.get('MATCH_SHOTS')
            if out:
                os.makedirs(out,exist_ok=True);c.shot(os.path.join(out,f'matching-{width}.png'))
        check('no browser exceptions',not web.problems(c.log))
    finally:
        proc.kill();proc.wait();shutil.rmtree(profile,ignore_errors=True)
    return 1 if fails else 0

if __name__=='__main__':
    raise SystemExit(main())
