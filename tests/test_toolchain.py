import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import sys

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools'))
import toolchain

class ToolchainTest(unittest.TestCase):
    def setUp(self):
        self.lock=toolchain.read_lock(ROOT/'tools/toolchain-lock.json')

    def test_exact_published_temurin_release_is_not_the_old_cache_label(self):
        package=self.lock['java_package']
        self.assertEqual('jdk-21.0.13.1+2',package['release_tag'])
        self.assertEqual('21.0.13+100000002.0.LTS',package['setup_version'])
        self.assertEqual('21.0.13.1+2-LTS',self.lock['runtime']['java'])
        self.assertEqual('bb8a93f9ae6e7a693b2b721e85dbeff26ae1a77447985a8d7afcdd9c7cf6222e',package['archive_sha256'])
        manual=(ROOT/'README.md').read_text()
        cache_path='Java_jdkfile_jdk/'+package['setup_version'].replace('+','-')+'/'+package['architecture']
        for command in ('export RUNNER_TOOL_CACHE="$(mktemp -d)"',
                        'python3 tools/toolchain.py java-archive "$jdk_archive"',
                        'export JAVA_HOME="$RUNNER_TOOL_CACHE/'+cache_path+'"',
                        'tar -xzf "$jdk_archive" --strip-components=1 -C "$JAVA_HOME"'):
            self.assertIn(command,manual)
        self.assertLess(manual.index('python3 tools/toolchain.py java-archive "$jdk_archive"'),
                        manual.index('tar -xzf "$jdk_archive"'))
        actual={'python':self.lock['runtime']['python'],'java':'21.0.13.1+2-LTS',
                'java_vendor':'Eclipse Adoptium','node':'v'+self.lock['runtime']['node'],'pnpm':self.lock['runtime']['pnpm']}
        toolchain.verify_versions(actual,self.lock)
        for version in ('21.0.13+2-LTS','21.0.13.1+3-LTS','21.0.13.2+2-LTS','21.0.13.1+2'):
            with self.subTest(version=version),self.assertRaisesRegex(ValueError,'java version mismatch'):
                toolchain.verify_versions(dict(actual,java=version),self.lock)
        with self.assertRaisesRegex(ValueError,'java vendor mismatch'):
            toolchain.verify_versions(dict(actual,java_vendor='Unrelated OpenJDK'),self.lock)

    def test_ordinary_jdk_archive_is_verified_before_local_install_and_cache_is_fresh(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);archive=root/'temurin.tar.gz';archive.write_bytes(b'ordinary synthetic archive bytes')
            lock=copy.deepcopy(self.lock);lock['java_package']['archive_sha256']=hashlib.sha256(archive.read_bytes()).hexdigest()
            cache=root/'tool-cache';cache.mkdir()
            toolchain.verify_java_archive(archive,cache,lock)
            archive.write_bytes(b'different bytes')
            with self.assertRaisesRegex(ValueError,'JDK archive checksum mismatch'):
                toolchain.verify_java_archive(archive,cache,lock)
            archive.write_bytes(b'ordinary synthetic archive bytes')
            existing=cache/'Java_jdkfile_jdk'/'some-version';existing.mkdir(parents=True)
            with self.assertRaisesRegex(ValueError,'pre-existing local-file JDK cache'):
                toolchain.verify_java_archive(archive,cache,lock)

    def test_runtime_java_home_matches_exact_local_archive_install(self):
        with tempfile.TemporaryDirectory() as d:
            cache=Path(d)
            expected=cache/'Java_jdkfile_jdk'/'21.0.13-100000002.0.LTS'/'x64'
            expected.mkdir(parents=True)
            toolchain.verify_java_home(str(expected),str(expected),cache,self.lock)
            with self.assertRaisesRegex(ValueError,'Java home'):
                toolchain.verify_java_home(str(cache/'old-hosted-cache'),str(expected),cache,self.lock)

    def test_verified_archive_must_precede_both_ordinary_setup_actions(self):
        original=(ROOT/'.github/workflows/release.yml').read_text()
        toolchain.verify_workflow(original,self.lock)
        for old,new in (
            ('python3 tools/toolchain.py java-archive "$RUNNER_TEMP/rikka-temurin.tar.gz"','true'),
            ('$(python3 tools/toolchain.py java-url)','https://example.invalid/ordinary'),
            ('distribution: jdkfile','distribution: temurin'),
            ("java-version: '21.0.13+100000002.0.LTS'","java-version: '21.0.13+2'"),
            ('jdkFile: ${{ runner.temp }}/rikka-temurin.tar.gz','jdkFile: ordinary-other.tar.gz'),
        ):
            self.assertIn(old,original)
            with self.subTest(old=old),self.assertRaisesRegex(ValueError,'toolchain'):
                toolchain.verify_workflow(original.replace(old,new,1),self.lock)

    def test_pinned_ordinary_workflow_and_reject_real_version_drift(self):
        original=(ROOT/'.github/workflows/release.yml').read_text()
        toolchain.verify_workflow(original,self.lock)
        cases=[('ubuntu-26.04','ubuntu-latest'),
               ('actions/checkout@'+self.lock['actions']['actions/checkout'],'actions/checkout@v4'),
               ("java-version: '21.0.13+100000002.0.LTS'","java-version: '21'"),
               ("node-version: '22.24.0'","node-version: 22"),
               ("version: '11.29.2'","version: 11"),
               ('pnpm install --frozen-lockfile','pnpm install'),
               ('aapt="$ANDROID_HOME/build-tools/37.0.0/aapt"','aapt="$(find \"$ANDROID_HOME/build-tools\" -name aapt | sort -V | tail -1)"')]
        for old,new in cases:
            with self.subTest(old=old):
                self.assertIn(old,original)
                with self.assertRaisesRegex(ValueError,'toolchain'):
                    toolchain.verify_workflow(original.replace(old,new,1),self.lock)

    def test_named_ordinary_action_steps_are_pinned_without_matching_run_text_or_release_jobs(self):
        original=(ROOT/'.github/workflows/release.yml').read_text()
        artifact='actions/upload-artifact@'+self.lock['actions']['actions/upload-artifact']
        # The combined ordinary pipeline adds two evidence actions and a display
        # receipt id. Check each real named action independently, never the raw run text.
        import re
        for job,title in [('device','Upload validated synthetic display screenshots only'),
                          ('build','Upload build CI evidence (whitelist)'),
                          ('device','Upload device CI evidence (whitelist)')]:
            pattern = r'(?ms)^      - name: '+re.escape(title)+r'\n.*?(?=^      - |^  \w+:|\Z)'
            steps = re.findall(pattern, original)
            self.assertEqual(1,len(steps),title)
            named=steps[0]
            self.assertEqual(1,named.count('        uses: '+artifact))
            toolchain.verify_workflow(original,self.lock)
            with self.subTest(title=title),self.assertRaisesRegex(ValueError,job+' unpinned or changed action: actions/upload-artifact'):
                toolchain.verify_workflow(original.replace(named,named.replace(artifact,'actions/upload-artifact@v4'),1),self.lock)

        # A setup action may use the other ordinary YAML spelling while keeping
        # its own versioned inputs. A multiline run body is not an action step.
        java='actions/setup-java@'+self.lock['actions']['actions/setup-java']
        setup='      - uses: '+java
        renamed='      - name: Set up locked Java\n        uses: '+java
        self.assertIn(setup,original)
        named_setup=original.replace(setup,renamed,1)
        run_text='      - name: Normal log note\n        run: |\n          uses: actions/checkout@v4\n'
        self.assertIn('  draft:\n',named_setup)
        harmless=named_setup.replace('  draft:\n',run_text+'  draft:\n',1)
        # Existing formal release jobs remain outside this separate ordinary toolchain scope.
        toolchain.verify_workflow(harmless,self.lock)
        changed=harmless.replace("java-version: '21.0.13+100000002.0.LTS'","java-version: '21'",1)
        self.assertRaisesRegex(ValueError,'build java-version drifted',toolchain.verify_workflow,changed,self.lock)

    def test_setup_requires_its_own_with_mapping_not_env_or_another_step(self):
        original=(ROOT/'.github/workflows/release.yml').read_text()
        java='actions/setup-java@'+self.lock['actions']['actions/setup-java']
        target='      - uses: '+java+"\n        with:\n          distribution: jdkfile\n          java-version: '21.0.13+100000002.0.LTS'\n          architecture: x64\n          jdkFile: ${{ runner.temp }}/rikka-temurin.tar.gz\n"
        self.assertIn(target,original)
        named=target.replace('      - uses: ', '      - name: Set up Java\n        uses: ',1)
        for step in (target,named):
            workflow=original.replace(target,step,1)
            toolchain.verify_workflow(workflow,self.lock)
            for mutation in (
                step.replace('        with:', '        env:',1),
                step.replace('        with:\n', '        env:\n',1)+'        with:\n          cache: gradle\n',
            ):
                with self.subTest(step=step.splitlines()[0],mutation=mutation), self.assertRaisesRegex(ValueError,'toolchain'):
                    toolchain.verify_workflow(original.replace(target,mutation,1),self.lock)

    def test_setup_env_same_input_name_is_independent_of_valid_with(self):
        original=(ROOT/'.github/workflows/release.yml').read_text()
        pnpm='pnpm/action-setup@'+self.lock['actions']['pnpm/action-setup']
        target='      - uses: '+pnpm+"\n        with:\n          version: '11.29.2'\n"
        self.assertIn(target,original)
        # Normal unrelated step-local environment may use the same YAML key as an action input.
        # It is not supplied to the action as an input and must not change verification.
        for step in (target+'        env:\n          version: local-diagnostics\n',
                     target.replace('        with:', '        env:\n          version: local-diagnostics\n        with:',1),
                     target.replace('      - uses: ', '      - name: Set up pnpm\n        uses: ',1)+'        env:\n          version: local-diagnostics\n'):
            with self.subTest(step=step):
                toolchain.verify_workflow(original.replace(target,step,1),self.lock)
        # Wrong real action input is still rejected even if an unrelated env has the expected value.
        wrong=target.replace("version: '11.29.2'","version: '11.29.1'",1)+"        env:\n          version: '11.29.2'\n"
        with self.assertRaisesRegex(ValueError,'toolchain'):
            toolchain.verify_workflow(original.replace(target,wrong,1),self.lock)

    def test_setup_with_direct_inputs_not_nested_same_name_or_duplicate(self):
        original=(ROOT/'.github/workflows/release.yml').read_text()
        node='actions/setup-node@'+self.lock['actions']['actions/setup-node']
        target='      - uses: '+node+"\n        with:\n          node-version: '22.24.0'\n"
        self.assertIn(target,original)
        # Different indentation is a valid block mapping, including blank lines and comments.
        valid=target.replace('        with:\n          node-version:', '        with: # locked action input\n            # note\n\n            node-version:')
        toolchain.verify_workflow(original.replace(target,valid,1),self.lock)
        with_first="      - with:\n          node-version: '22.24.0' # locked\n        uses: "+node+'\n'
        toolchain.verify_workflow(original.replace(target,with_first,1),self.lock)
        multiline_other=target+"          cache-dependency-path: |\n            web-ui/pnpm-lock.yaml\n            node-version: local-diagnostics\n"
        toolchain.verify_workflow(original.replace(target,multiline_other,1),self.lock)
        for mutation in (
            target+"        with:\n          node-version: '22.24.0'\n",
            target.replace('          node-version:', '          nested:\n            node-version:'),
            target.replace("node-version: '22.24.0'\n","node-version: 22.24.0\n            newer\n"),
            target.replace("with:\n          node-version: '22.24.0'","with: null"),
            target.replace('        with:\n', "        with:\n          node-version: '22.24.0'\n"),
        ):
            with self.subTest(mutation=mutation), self.assertRaisesRegex(ValueError,'toolchain'):
                toolchain.verify_workflow(original.replace(target,mutation,1),self.lock)

    def test_source_gate_checks_lock_bytes_gradle_and_same_sqlite_coordinate(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d); lock=copy.deepcopy(self.lock)
            def put(name,data):
                f=root/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_bytes(data)
                return f
            props=put('gradle/wrapper/gradle-wrapper.properties',(f'distributionUrl={lock["gradle"]["url"]}\ndistributionSha256Sum={lock["gradle"]["distribution_sha256"]}\n').encode())
            catalog=put('gradle/libs.versions.toml',(f'sqlite-android = "{lock["sqlite"]["version"]}"\n').encode())
            put('settings.gradle.kts',toolchain.SQLITE_REPOSITORY.encode())
            for name in lock['source_sha256']:
                f=root/name
                if not f.exists():f=put(name,b'ordinary frozen file')
                lock['source_sha256'][name]=hashlib.sha256(f.read_bytes()).hexdigest()
            toolchain.verify_source(root,lock)
            lockfile=root/'web-ui/pnpm-lock.yaml';old=lockfile.read_bytes();lockfile.write_bytes(old+b'\nchanged')
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_source(root,lock)
            lockfile.write_bytes(old)
            old=props.read_bytes();props.write_text(props.read_text().replace(lock['gradle']['distribution_sha256'],'0'*64))
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_source(root,lock)
            props.write_bytes(old)
            old=catalog.read_bytes();catalog.write_text(catalog.read_text().replace(lock['sqlite']['version'],'-SNAPSHOT'))
            lock['source_sha256']['gradle/libs.versions.toml']=hashlib.sha256(catalog.read_bytes()).hexdigest()
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_source(root,lock)
            catalog.write_bytes(old)
            lock['source_sha256']['gradle/libs.versions.toml']=hashlib.sha256(old).hexdigest()
            (root/'settings.gradle.kts').write_text('mavenLocal()\n')
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_source(root,lock)

    def test_runtime_exact_versions_and_sdk_revision_checks(self):
        expected=self.lock['runtime'];valid={'python':expected['python'],'java':expected['java'],'java_vendor':self.lock['java_package']['vendor'],'node':'v'+expected['node'],'pnpm':expected['pnpm']}
        toolchain.verify_versions(valid,self.lock)
        for label,replacement in [('python','3.14.5'),('java','21.0.13+3-LTS'),('node','v22.25.0'),('pnpm','11.29.3')]:
            with self.subTest(label=label),self.assertRaisesRegex(ValueError,'toolchain'):
                toolchain.verify_versions(dict(valid,**{label:replacement}),self.lock)
        with tempfile.TemporaryDirectory() as d:
            sdk=Path(d)
            for name,version in self.lock['sdk'].items():
                path=sdk/name/'source.properties';path.parent.mkdir(parents=True,exist_ok=True);path.write_text('Pkg.Revision='+version+'\n')
            (sdk/'build-tools/37.0.0/aapt').write_bytes(b'fixture presence only')
            toolchain.verify_sdk(sdk,self.lock)
            path=sdk/'platforms/android-37.2/source.properties';path.write_text('Pkg.Revision=3\n')
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_sdk(sdk,self.lock)

    def test_resolved_sqlite_cache_is_checked_not_just_version_label(self):
        with tempfile.TemporaryDirectory() as d:
            base=Path(d);lock=copy.deepcopy(self.lock);data=b'ordinary synthetic AAR fixture';meta=b'ordinary metadata fixture'
            lock['sqlite']['aar_sha256']=hashlib.sha256(data).hexdigest();lock['sqlite']['pom_sha256']=hashlib.sha256(meta).hexdigest()
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_sqlite_cache(base,lock)
            root=base/'caches/modules-2/files-2.1'/lock['sqlite']['group']/lock['sqlite']['module']/lock['sqlite']['version']
            f=root/'hash'/('sqlite-android-'+lock['sqlite']['version']+'.aar');f.parent.mkdir(parents=True);f.write_bytes(data)
            pom=root/'pomhash'/('sqlite-android-'+lock['sqlite']['version']+'.pom');pom.parent.mkdir();pom.write_bytes(meta)
            toolchain.verify_sqlite_cache(base,lock)
            pom.write_bytes(b'different metadata')
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_sqlite_cache(base,lock)
            pom.write_bytes(meta);f.write_bytes(b'different runtime archive')
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_sqlite_cache(base,lock)
            f.write_bytes(data)
            other=root/'otherhash'/f.name;other.parent.mkdir();other.write_bytes(b'same coordinate, changed binary')
            with self.assertRaisesRegex(ValueError,'toolchain'):toolchain.verify_sqlite_cache(base,lock)

if __name__=='__main__':unittest.main()
