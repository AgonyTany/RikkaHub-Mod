"""Publish only the already released, public metadata. Never change app branches."""
import base64,json,os,subprocess
from pathlib import Path
from prepare import BASE,require

def api(path,body=None):
    cmd=['gh','api','repos/'+BASE['repository']+'/'+path]
    if body is not None: cmd+=['-X','POST' if path!='git/refs/heads/updates' else 'PATCH','--input','-']
    return json.loads(subprocess.check_output(cmd,input=json.dumps(body).encode() if body is not None else None))

def sync(raw):
    meta=json.loads(raw);version=meta['version'];tag='v'+version
    current=api('releases/latest')
    require(current['tag_name']==tag,'not latest')
    file=next(a for a in current['assets'] if a['name']=='original.json')
    import hashlib
    require('sha256:'+hashlib.sha256(raw).hexdigest()==file['digest'],'wrong digest')
    refs=api('git/matching-refs/heads/updates')
    parents=[r['object']['sha'] for r in refs if r['ref']=='refs/heads/updates']
    tree=api('git/trees',{'tree':[{'path':'original.json','mode':'100644','type':'blob','content':raw.decode()}]})['sha']
    if parents and api('git/commits/'+parents[0])['tree']['sha']==tree: return
    sha=api('git/commits',{'tree':tree,'message':'Mirror published update metadata '+tag,'parents':parents})['sha']
    if parents: api('git/refs/heads/updates',{'sha':sha,'force':False})
    else: api('git/refs',{'ref':'refs/heads/updates','sha':sha})
    print(tag,sha)
if __name__=='__main__': sync(Path('original.json').read_bytes())
