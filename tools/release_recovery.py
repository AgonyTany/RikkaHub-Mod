"""Classify ordinary release-recovery observations, entirely offline.

This is an advisory triage reader, not a release gate or authorization. It
does not fetch a repository, verify signatures/proof bytes, publish, mirror,
delete anything, or output external mutation commands.
"""
import argparse
import json
from pathlib import Path
import re

from release_assets import BASE, COMMIT, HEX, MAX_ASSET, META, SUMS, names, strict_json

VERSION = f"{BASE['version']}.{BASE['revision']}"
MAX_OBSERVATIONS = 1024 * 1024
JOBS = {'check':'success','build':'success','device':'success','draft':'success','publish':'skipped'}


def positive_id(value):
    return type(value) is int and 0 < value < 2**63


def is_sha(value, pattern=COMMIT):
    return isinstance(value,str) and pattern.fullmatch(value) is not None


def version_order(tag):
    if not isinstance(tag,str) or not re.fullmatch(r'v\d{1,9}(?:\.\d{1,9}){3}',tag):
        return None
    return tuple(map(int,tag[1:].split('.')))


def result(classification, reason, *, published=False, mirror='unknown'):
    # The observation may be stale, incomplete, or manually recorded. Even
    # recheck recommendations are NOT authorization or proof of a public asset.
    return {'classification':classification, 'reason':reason,
            'publication_observed':published, 'mirror_observation':mirror,
            'writes_allowed':False, 'is_release_verification':False}


def asset_metadata(rows, version):
    wanted = set(names({'version':version})+[META,SUMS])
    if not isinstance(rows,list) or len(rows) != len(wanted):
        return None
    actual={};ids=set()
    for row in rows:
        if not isinstance(row,dict):
            return None
        name=row.get('name');aid=row.get('id');size=row.get('size');digest=row.get('digest')
        if (not isinstance(name,str) or name not in wanted or name in actual or
            not positive_id(aid) or aid in ids or type(size) is not int or not 0<size<=MAX_ASSET or
            row.get('state')!='uploaded' or not isinstance(digest,str) or
            not digest.startswith('sha256:') or not is_sha(digest[7:],HEX)):
            return None
        actual[name]=digest[7:];ids.add(aid)
    return actual if set(actual)==wanted else None


def history_observation(history,candidate,tag,release_id,*,retained=False):
    """Only a recorded plausible historical identity; original gates still required."""
    if not isinstance(history,dict):
        return False
    return (
        positive_id(history.get('run_id')) and positive_id(history.get('release_id')) and
        history['release_id']==release_id and history.get('candidate_sha')==candidate and
        history.get('tag')==tag and type(history.get('run_attempt')) is int and
        history['run_attempt']==1 and history.get('status')=='completed' and
        history.get('conclusion')=='success' and history.get('jobs')==JOBS and
        history.get('proof_upload')=='success' and positive_id(history.get('proof_artifact_id')) and
        is_sha(history.get('proof_digest'),HEX) and history.get('proof_expired') is False and
        type(history.get('proof_origin_run_id')) is int and history['proof_origin_run_id']==history['run_id'] and
        history.get('proof_origin_candidate_sha')==candidate and
        history.get('proof_artifact_name')==f"draft-release-proof-{history['run_id']}" and
        (not retained or history.get('retained_authenticated_proof') is True)
    )


def mirror_observation(state, original):
    if not isinstance(state,dict):
        return 'unknown'
    if state.get('state')=='absent':
        return 'absent' if state.get('ref_sha') is None and state.get('original_sha256') is None else 'unknown'
    if (state.get('state')!='present' or not is_sha(state.get('ref_sha')) or
        state.get('only_original_json') is not True or not is_sha(state.get('original_sha256'),HEX)):
        return 'unknown'
    return 'matches' if state['original_sha256']==original else 'different'


def classify(snapshot,candidate,version):
    tag='v'+version; target_order=version_order(tag)
    if not is_sha(candidate) or version!=VERSION:
        return result('unknown_snapshot','Explicit candidate and version must match the selected pinned checkout.')
    if (not isinstance(snapshot,dict) or type(snapshot.get('schema')) is not int or snapshot['schema']!=1 or
        snapshot.get('repository')!=BASE['repository'] or snapshot.get('complete') is not True or
        not is_sha(snapshot.get('main_sha')) or 'target_tag_sha' not in snapshot or
        ('target_tag_sha' in snapshot and snapshot['target_tag_sha'] is not None and not is_sha(snapshot['target_tag_sha']))):
        return result('unknown_snapshot','A complete, exact read-only observation is needed; a timeout is not absence.')
    latest=snapshot.get('latest');rows=snapshot.get('matching_releases')
    if (not isinstance(latest,dict) or not positive_id(latest.get('id')) or
        latest.get('draft') is not False or latest.get('prerelease') is not False or
        version_order(latest.get('tag_name')) is None or not isinstance(rows,list)):
        return result('unknown_snapshot','Latest public release or complete target release list was not established.')
    latest_order=version_order(latest['tag_name'])
    tag_sha=snapshot['target_tag_sha']
    if tag_sha is not None and tag_sha!=candidate:
        return result('state_conflict','Existing target tag does not resolve to the requested candidate.')
    if len(rows)>1:
        return result('state_conflict','Multiple matching release records; stop and preserve all observed IDs.')
    if not rows:
        if tag_sha is not None or latest_order>=target_order or snapshot['main_sha']!=candidate:
            return result('state_conflict','Target tag, non-newer version, or different main prevents a new draft.')
        return result('draft_target_recheck','No target tag or release was observed. Only a separately authorized fresh ordinary draft attempt after the original target/preparation gates can proceed.')

    release=rows[0]
    if (not isinstance(release,dict) or not positive_id(release.get('id')) or
        release.get('tag_name')!=tag or release.get('target_commitish')!=candidate or
        release.get('name')!=f'RikkaHub Mod {version}' or release.get('prerelease') is not False or
        type(release.get('draft')) is not bool):
        return result('state_conflict','Observed target release metadata conflicts with the selected candidate.')
    assets=asset_metadata(release.get('assets'),version)
    history=snapshot.get('history')
    if release['draft']:
        if latest_order>=target_order or snapshot['main_sha']!=candidate or latest['id']==release['id']:
            return result('state_conflict','Observed draft is no longer a newer exact main target, or public state conflicts.')
        if assets is None or not history_observation(history,candidate,tag,release['id']):
            return result('draft_blocked','An unpublished draft already exists with incomplete assets or unestablished successful original run/proof. Do not create another, recreate proof, or publish; owner must review recovery separately.')
        return result('draft_review_recheck','An exact unpublished draft and plausible historical proof were observed. Only separate owner authorization and ALL existing draft-proof, asset, candidate and publication gates may permit the original publish path.')

    # Already-public is a distinct terminal branch. Never recommend publishing again.
    if tag_sha!=candidate or assets is None:
        return result('state_conflict','Public tag or complete asset metadata did not match the requested candidate.')
    if latest_order>target_order and latest['id']!=release['id']:
        return result('public_not_latest','Target publication observed, but a newer public release is latest. Do not copy older metadata into updates.',published=True)
    if latest['tag_name']!=tag or latest['id']!=release['id']:
        return result('state_conflict','Public target and latest observation disagree.')
    observed=mirror_observation(snapshot.get('updates'),assets['original.json'])
    if observed=='matches':
        return result('public_mirror_matches_observed','Latest exact publication and existing mirror byte digest match the declared original.json digest. No repeat action; this is not independent release verification.',published=True,mirror=observed)
    if observed=='unknown':
        return result('public_mirror_unknown','Public release observed, but mirror tree or bytes are unknown or unexpected. Collect exact read-only evidence; do not write.',published=True)
    if not history_observation(history,candidate,tag,release['id'],retained=True):
        return result('public_mirror_blocked','Public release observed and mirror differs or is absent, but retained authenticated original proof/history is not established. Hold; never reconstruct proof or republish.',published=True,mirror=observed)
    return result('public_mirror_recheck','Public latest release and stale/absent mirror observed. Only separately authorized mirror recovery after original retained proof, independent source, published asset, tag, signature and latest-digest revalidation; do not publish again.',published=True,mirror=observed)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--snapshot',type=Path,required=True,help='local sanitized read-only observations JSON')
    parser.add_argument('--candidate',required=True)
    parser.add_argument('--version',required=True)
    args=parser.parse_args()
    try:
        p=args.snapshot
        if p.is_symlink() or not p.is_file() or p.stat().st_size>MAX_OBSERVATIONS:
            raise ValueError('invalid snapshot input')
        snapshot=strict_json(p.read_bytes())
    except (OSError,ValueError,UnicodeError,TypeError,RecursionError):
        answer=result('unknown_snapshot','Local snapshot could not be read as complete ordinary JSON. No action is authorized.')
    else:
        answer=classify(snapshot,args.candidate,args.version)
    # JSON only, no raw observations, credentials, release notes or command text.
    print(json.dumps(answer,ensure_ascii=False,sort_keys=True))


if __name__=='__main__':
    main()
