"""Test-only supplement: extract actual HTTP/refresh/VM fields and run pinned JVM fixtures.
Never copy the synthetic Android/persistence adapters into the application source tree.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import urllib.request

HERE=Path(__file__).resolve().parent
def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def install_jars(destination):
    destination.mkdir(parents=True,exist_ok=True)
    paths=[]
    for item in json.loads((HERE/'dependencies.json').read_text()):
        path=destination/item['file']
        if not path.exists():
            with urllib.request.urlopen('https://repo.maven.apache.org/maven2/'+item['maven'],timeout=90) as response:
                with path.open('wb') as output:
                    shutil.copyfileobj(response,output)
        if sha(path)!=item['sha256']:
            raise ValueError(f'Fixture dependency SHA-256 mismatch: {path.name}')
        paths.append(path)
    return paths

def checked(args):
    subprocess.run([str(arg) for arg in args],check=True)
def compile_sources(paths,dest,jars):
    cp=os.pathsep.join(map(str,jars))
    plugin=next(f for f in jars if f.name.startswith('kotlin-serialization-compiler-plugin-embeddable-'))
    checked(['java','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17',
             '-classpath',cp,'-Xplugin='+str(plugin),'-d',dest,*paths])
    return os.pathsep.join((str(dest),cp))

def run(source,cache):
    with tempfile.TemporaryDirectory(prefix='rikka-supplemental-') as directory:
        work=Path(directory)
        jars=install_jars(cache if cache is not None else work/'jars')
        out=work/'source';out.mkdir()
        for name in ('extract_lifecycle.py','extract_update.py'):
            checked([sys.executable,HERE/name,source,out])
        common=[out/name for name in ('Request.kt','UpdateCheckerSlice.kt','UiState.kt','UpdateChannel.kt','UpdateSources.kt')]
        offline=[HERE/name for name in ('Settings.kt','Log.kt','Scope.kt','OtherLifecycleTest.kt','ViewModelRecoveryProbe.kt','ExactFixtureRunner.kt')]
        runtime=compile_sources(sorted(out.glob('*.kt'))+offline,work/'normal.jar',jars)
        checked(['java','-cp',runtime,'fixture.ExactFixtureRunnerKt',HERE/'expected.txt',
                 'me.rerere.mediagen.provider.providers.OtherLifecycleTest',
                 'me.rerere.mediagen.provider.providers.AtomicRefreshLifecycleTest',
                 'me.rerere.mediagen.provider.providers.AtomicRefreshBoundaryTest',
                 'me.rerere.rikkahub.utils.ViewModelRecoveryProbe'])
        play=compile_sources(common+[HERE/name for name in ('Settings.kt','Log.kt','ScopePlay.kt','PlayProbe.kt')],work/'play.jar',jars)
        checked(['java','-cp',play,'me.rerere.rikkahub.utils.PlayProbeKt'])

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('source',type=Path)
    parser.add_argument('--jars-dir',type=Path)
    args=parser.parse_args()
    run(args.source.resolve(),args.jars_dir.resolve() if args.jars_dir else None)
