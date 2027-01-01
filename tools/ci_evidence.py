"""Compact, allowlisted evidence for ordinary verify CI, never a replacement for CI gates.

The workflow's original tests and checks remain authoritative. This reader records
actual test results (or their absence) even when a preceding step fails. It never
copies arbitrary exception messages, system-out, runner environments or APKs.
"""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
import math
import os
from pathlib import Path
import re
import runpy
import xml.etree.ElementTree as ET

from test_reports import REPORT_ROOTS as JVM_ROOTS

HERE = Path(__file__).resolve().parent
DEVICE_ROOTS = runpy.run_path(str(HERE / 'device-reports.py'))['REPORT_ROOTS']
DISPLAY = runpy.run_path(str(HERE / 'display-proof.py'))
NAMES = DISPLAY['NAMES']
MEASUREMENTS = (
    'isolated-vm-text-count', '64-tools-cold-plan-and-enumerate',
    '64-tools-warm-collision-filter', '256-market-catalog-parse',
    '128-installed-256-market-updates',
)
PERF_LINE = re.compile(
    r'^I/RikkaPerf\(\s*\d+\):\s*([a-z0-9-]+) warmup=(\d{1,8}) samples=(\d{1,8}) '
    r'median_ms=([0-9.]{1,32}) p95_ms=([0-9.]{1,32})$'
)
KNOWN_STEPS = {'success', 'failure', 'cancelled', 'skipped'}
RESULTS = ('passed', 'failed', 'skipped', 'missing', 'duplicate')
SAFE_LIMIT = 16 * 1024 * 1024


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def safe_text(path):
    """Read a bounded normal output without returning arbitrary text to the artifact."""
    try:
        if path.is_symlink() or not path.is_file() or path.stat().st_size > SAFE_LIMIT:
            return None
        return path.read_text(encoding='utf-8', errors='replace')
    except OSError:
        return None


def outcome(key):
    val = os.environ.get(key, '')
    return val if val in KNOWN_STEPS else 'not_observed'


def metadata():
    fields = {
        'candidate_sha': ('GITHUB_SHA', r'[0-9a-f]{40}'),
        'upstream_sha': ('UPSTREAM_SHA', r'[0-9a-f]{40}'),
        'run_id': ('GITHUB_RUN_ID', r'[1-9][0-9]{0,18}'),
        'attempt': ('GITHUB_RUN_ATTEMPT', r'[1-9][0-9]{0,8}'),
        'version': ('VERSION', r'[0-9]{1,8}(?:\.[0-9]{1,8}){3}'),
        # Verify of a new upstream may not know its code until the build.
        'code': ('CODE', r'(?:[1-9][0-9]{0,9})?'),
    }
    result = {}
    for field, (key, pattern) in fields.items():
        value = os.environ.get(key, '')
        if not re.fullmatch(pattern, value):
            raise ValueError('Missing or invalid fixed CI identity: ' + field)
        result[field] = value
    return result


def test_evidence(source, kind):
    path = HERE / f'{kind}-test-cases.json'
    manifest = json.loads(path.read_text())
    roots = DEVICE_ROOTS if kind == 'device' else JVM_ROOTS
    if set(manifest) != set(roots):
        raise ValueError('Test evidence manifest and fixed report roots disagree')
    states = {}
    unknown = unreadable = report_count = 0
    modules = {}
    for module, expected in manifest.items():
        counts = defaultdict(list)
        wanted = set(expected)
        if not wanted or len(wanted) != len(expected):
            raise ValueError('Empty or duplicate declared test module')
        directory = source / roots[module]
        reports = directory.rglob('TEST-*.xml') if kind == 'device' else directory.glob('TEST-*.xml')
        for report in sorted(reports):
            report_count += 1
            try:
                if report.is_symlink() or report.stat().st_size > SAFE_LIMIT:
                    raise ValueError('Invalid bounded report')
                cases = list(ET.parse(report).iter('testcase'))
            except (OSError, ET.ParseError, ValueError):
                unreadable += 1
                continue
            for case in cases:
                identity = f"{case.get('classname','')}.{case.get('name','')}"
                if identity not in wanted:
                    unknown += 1
                    continue
                if case.find('failure') is not None or case.find('error') is not None:
                    result = 'failed'
                elif case.find('skipped') is not None:
                    result = 'skipped'
                else:
                    result = 'passed'
                counts[identity].append(result)
        this = {
            identity: ('missing' if not counts[identity] else
                       'duplicate' if len(counts[identity]) != 1 else counts[identity][0])
            for identity in expected
        }
        if set(this) & set(states) or len(this) != len(expected):
            raise ValueError('Duplicate declared test identity')
        states.update(this)
        modules[module] = {state: sum(value == state for value in this.values()) for state in RESULTS}
    totals = {state: sum(value == state for value in states.values()) for state in RESULTS}
    return {
        'kind': kind, 'manifest_sha256': sha(path), 'expected': len(states),
        'counts': totals, 'modules': modules, 'identities': states,
        'unknown_cases': unknown, 'unreadable_reports': unreadable, 'report_files': report_count,
        'all_expected_pass': totals['passed'] == len(states) and unknown == unreadable == 0,
    }


def python_evidence(path):
    text = safe_text(path)
    result = {'outcome': 'not_observed', 'tests': None}
    if text is None:
        return result
    # Exactly one ordinary unittest summary; do not retain test names or tracebacks.
    totals = re.findall(r'^Ran (\d{1,9}) tests? in [0-9.]+s\s*$', text, re.M)
    endings = re.findall(r'^(OK(?: \(skipped=\d+\))?|FAILED(?: \([a-z0-9=, ]+\))?)$', text, re.M)
    if len(totals) == len(endings) == 1:
        result['tests'] = int(totals[0])
        end = endings[0]
        if end == 'OK' and result['tests'] > 0:
            result['outcome'] = 'passed'
        elif end.startswith('OK (skipped='):
            result['outcome'] = 'passed_with_skips'
            result['skipped'] = int(re.search(r'skipped=(\d+)', end)[1])
        elif end.startswith('FAILED'):
            result['outcome'] = 'failed'
        else:
            result['outcome'] = 'incomplete'
    else:
        result['outcome'] = 'incomplete'
    return result


def supplemental_evidence(path):
    expected_path = HERE / 'regression-fixtures/expected.txt'
    expected = [line for line in expected_path.read_text().splitlines() if line.strip()]
    if not expected or len(expected) != len(set(expected)):
        raise ValueError('Invalid supplemental identity manifest')
    text = safe_text(path) or ''
    found = re.findall(r'^SUPPLEMENTAL CASE PASS ([^\r\n]+)$', text, re.M)
    counts = Counter(found)
    result = {
        identity: 'passed' if counts[identity] == 1 else ('duplicate' if counts[identity] else 'missing')
        for identity in expected
    }
    unknown = sum(v for k, v in counts.items() if k not in result)
    terminal = text.splitlines().count(f'SUPPLEMENTAL PASS: {len(expected)} exact synthetic source-slice identities, not Android device tests')
    return {
        'manifest_sha256': sha(expected_path), 'expected': len(expected),
        'identities': result, 'unknown_cases': unknown,
        'all_expected_pass': terminal == 1 and not unknown and all(x == 'passed' for x in result.values()),
        'play_zero_requests': text.splitlines().count('PLAY_UPDATE_GATE calls=0 visibleLoading=true') == 1,
    }


def package_evidence(source, run, step):
    expected = {'name': 'me.rerere.rikkahub', 'version': run['version'],
                'code': run['code'], 'abi': 'arm64-v8a'}
    text = safe_text(source.parent / 'badging.txt') or ''
    pkgs = re.findall(r"^package: name='([^']*)' versionCode='([^']*)' versionName='([^']*)'", text, re.M)
    abi = text.splitlines().count("native-code: 'arm64-v8a'") == 1
    code = pkgs[0][1] if len(pkgs) == 1 and re.fullmatch(r'[1-9][0-9]{0,9}', pkgs[0][1]) else None
    matches = (len(pkgs) == 1 and pkgs[0][0] == expected['name'] and
               pkgs[0][2] == run['version'] and bool(code) and
               (not run['code'] or code == run['code']) and abi)
    return {'expected': expected, 'observed_version_code': code,
            'matches_expected': matches, 'verified': matches and step == 'success'}


def performance_evidence(text):
    rows = defaultdict(list)
    for line in text.splitlines():
        match = PERF_LINE.fullmatch(line)
        if match is None or match[1] not in MEASUREMENTS:
            continue
        try:
            median, p95 = float(match[4]), float(match[5])
            warmup, samples = int(match[2]), int(match[3])
        except ValueError:
            continue
        if not (math.isfinite(median) and math.isfinite(p95) and samples > 0 and 0 <= median <= p95):
            continue
        rows[match[1]].append({'status': 'observed', 'warmup': warmup, 'samples': samples,
                               'median_ms': median, 'p95_ms': p95})
    return {
        name: (rows[name][0] if len(rows[name]) == 1 else
               {'status': 'duplicate' if rows[name] else 'not_observed'})
        for name in MEASUREMENTS
    }


def display_evidence(source, runner, output, text, steps):
    # Only known synthetic capture receipt fields, never raw log lines.
    receipts = defaultdict(list)
    for line in text.splitlines():
        prefix = DISPLAY['LOG_TAG'].match(line)
        match = DISPLAY['RECEIPT'].fullmatch(line[prefix.end():]) if prefix else None
        if match and match[1] in NAMES and all(len(match[i]) <= 8 for i in (2, 3, 4)):
            w, h, n = (int(match[i]) for i in (2, 3, 4))
            if 100 < w <= 4096 and 50 < h <= 4096 and 1000 < n <= 10 * 1024 * 1024:
                receipts[match[1]].append({'width': w, 'height': h, 'bytes': n, 'sha256': match[5]})
    view = {
        name: (dict(status='observed', **receipts[name][0]) if len(receipts[name]) == 1 else
               {'status': 'duplicate' if receipts[name] else 'not_observed'})
        for name in NAMES
    }
    result = {'receipts': view, 'validated': False, 'copied_for_failed_or_missing_upload': False}
    if any(len(receipts[name]) != 1 for name in NAMES):
        return result

    # Use only the same generated synthetic fixture paths as the original passing device proof.
    # On a failure before display-proof creation, AGP's original additional outputs still exist.
    proof_dir = runner / 'display-proof'
    additional = source / 'app/build/outputs/connected_android_test_additional_output'
    if proof_dir.is_symlink() or additional.is_symlink():
        return result
    try:
        # Reuse the existing strict receipt parser too: malformed or out-of-scope capture receipt
        # is a validation failure, not a reason to publish arbitrary data.
        checked = DISPLAY['read_receipts'](runner / 'rikka-perf.log')
    except (OSError, ValueError, OverflowError):
        return result

    def verified_set(directory, recursive):
        # Each candidate directory must independently contain a complete, unique,
        # receipt-matching set. Never combine a copied prefix with original files.
        accepted = {}
        pixels = set()
        try:
            for name in NAMES:
                candidates = list(directory.rglob(name)) if recursive else [directory / name]
                if len(candidates) != 1 or candidates[0].is_symlink():
                    return None
                actual = DISPLAY['png_identity'](candidates[0])
                if actual[:4] != checked[name] or actual[-1] in pixels:
                    return None
                content = candidates[0].read_bytes()
                if hashlib.sha256(content).hexdigest() != actual[3]:
                    return None
                pixels.add(actual[-1])
                accepted[name] = content
        except (OSError, ValueError, OverflowError):
            return None
        return accepted

    # A normal earlier copy can stop midway, leaving a partial proof directory.
    # Prefer a fully validated proof; otherwise start again from the complete
    # original AGP additional outputs, without relaxing any validation.
    accepted = verified_set(proof_dir, False) if proof_dir.is_dir() else None
    if accepted is None:
        accepted = verified_set(additional, True)
    if accepted is None:
        return result
    result['validated'] = True
    if steps['display_upload'] != 'success':
        # Preserve exactly three fully verified synthetic images only when the original
        # passing screenshot artifact was not uploaded. No duplicate successful capture.
        for name in NAMES:
            (output / name).write_bytes(accepted[name])
        result['copied_for_failed_or_missing_upload'] = True
    return result


def summary(data):
    run, tests = data['run'], data['tests']
    lines = [
        f"### Ordinary {data['job']} CI evidence (not the CI verdict)",
        f"Candidate `{run['candidate_sha']}` · run {run['run_id']} attempt {run['attempt']}",
        f"Version {run['version']} · upstream `{run['upstream_sha']}`",
        'Step outcomes: ' + ', '.join(f'{k}={v}' for k, v in data['steps'].items()),
        f"Actual {tests['kind']} reports: **{tests['counts']['passed']} / {tests['expected']} passed**.",
        'Non-passing: ' + ', '.join(f'{k}={v}' for k, v in tests['counts'].items() if k != 'passed'),
        f"Unknown cases: {tests['unknown_cases']}; unreadable reports: {tests['unreadable_reports']}.",
        f"Python receipt: {data['python']['outcome']} ({data['python']['tests']} tests).",
    ]
    problems = [(i, s) for i, s in tests['identities'].items() if s != 'passed']
    for identity, state in problems[:20]:
        lines.append(f'- `{identity}`: {state}')
    if len(problems) > 20:
        lines.append('- Remaining exact non-passing identities are in the JSON evidence.')
    if data['job'] == 'device':
        d = data['display']
        lines.append(f"Validated synthetic captures: {d['validated']}; copied for missing upload: {d['copied_for_failed_or_missing_upload']}. Visual review is separate.")
    else:
        lines.append(f"Expected APK identity verified: {data['package']['verified']}. This evidence contains no APK.")
        lines.append(f"Supplemental synthetic identity receipt: {data['supplemental']['all_expected_pass']}; Play zero requests: {data['supplemental']['play_zero_requests']}.")
    return '\n'.join(lines) + '\n'


def main(args):
    run = metadata()
    output = args.output
    # A new output directory ensures stale files cannot become evidence.
    output.mkdir(parents=True, exist_ok=False)
    steps = {'integration': outcome('CI_INTEGRATION_RESULT'), 'execution': outcome('CI_EXECUTION_RESULT')}
    data = {
        'schema_version': 1, 'job': args.kind, 'run': run, 'steps': steps,
        'tests': test_evidence(args.source, 'device' if args.kind == 'device' else 'jvm'),
        'python': python_evidence(args.runner_temp / 'rikka-ci-python.log'),
    }
    if args.kind == 'device':
        steps['display_upload'] = outcome('CI_DISPLAY_UPLOAD_RESULT')
        text = safe_text(args.runner_temp / 'rikka-perf.log') or ''
        data['performance'] = performance_evidence(text)
        data['display'] = display_evidence(args.source, args.runner_temp, output, text, steps)
    else:
        steps['package'] = outcome('CI_PACKAGE_RESULT')
        data['package'] = package_evidence(args.source, run, steps['package'])
        data['supplemental'] = supplemental_evidence(args.runner_temp / 'rikka-ci-supplemental.log')
    (output / f'{args.kind}.json').write_text(json.dumps(data, indent=2, sort_keys=True) + '\n', encoding='utf-8')
    path = os.environ.get('GITHUB_STEP_SUMMARY')
    if path:
        with open(path, 'a', encoding='utf-8') as stream:
            stream.write(summary(data))
    # Preservation is distinct from the original pass/fail gate.
    print(f"Recorded ordinary {args.kind} evidence for {run['candidate_sha']}: "
          f"{data['tests']['counts']['passed']}/{data['tests']['expected']} exact actual test identities.")


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--kind', choices=('build', 'device'), required=True)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--runner-temp', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    main(parser.parse_args())
