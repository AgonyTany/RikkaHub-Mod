# Native regression and optimized ARM64 runtime evidence (#41)

This coverage checklist is **HOLD**, not a completed certification or a release authorization.
Keep the existing exact JVM/device gates and formal release evidence policy.

## Existing CI and remaining coverage

At outer baseline `6002dcf9701af1d5b68d6f15e0859de46f4577aa`, upstream
`d5ff9163dd2302e65faeb55017dc01646a066298`, the ordinary device job runs
selected Debug tests on an x86_64 API 34 Google APIs emulator. The separate build
job compiles `assembleGithubRelease` and validates package/version/ABI through AAPT
badging. App release configuration has optimization enabled and no signing config.
Successful assembly and ABI metadata are not evidence that the optimized ARM64
process runs. A Debug emulator does not validate the production release variant.

This candidate adds 118 exact original, ordinary host regression identities from
18 data, serialization, presentation, text/diff, FTS and version test sources.
It retains all 501 original JVM and all 76 device identities, so the isolated gate
requires 619 JVM and 76 device identities. Integrate concurrent work by exact
identity, retaining every previous gate/task/flag; future totals may grow.
Current proposed B4 integration retains all 545 prior JVM and 96 device identities; the 118 initial native additions have no overlap with those JVM identities, so the proposed union is 663 JVM and 96 device identities. UI is an explicit additional Debug host task; AI retains the Release-only option. These are source enrollment counts, not completed CI.
A subsequent ordinary whole-class review supplies another 33 classes and 160 exact source identities (AI39, app121); each supplied source SHA and identity was checked against the proposed B4 source. Combined proposed counts are 823 JVM and 96 device source identities. Three mixed app classes remain out of whole-class dispatch: seven possible normal methods need explicit method-level selection/verification, four other methods remain HOLD. The combined source enrollment does not establish these classes executed or passed CI.
A second normal-transport review enrolls 24 whole classes and 140 exact source identities (AI71, app69), limited to the supplied literal, synthetic, intercepted or fake-callback normal fixtures; source bytes and all selected identities match. The proposed B4 source inventory is now 963 JVM and 96 device. Five additional mixed classes remain excluded from whole-class dispatch (29 possible normal methods pending explicit method selection and 13 other methods HOLD). Across both cohorts, eight mixed classes remain excluded; no omitted methods are counted as executed or passed. Other B5-owned and deferred census entries await their own exact safe enrollment and actual gates.
The final reviewed B4 extension enrolls 144 exact methods in 19 terminal Java classes, 2 ImageCrop UI methods, 12 bundled PDF methods (independent author actually ran 12/12 in both modes on matching source/resource hashes), exactly 36 admitted methods in eight earlier mixed classes, and 62 reviewed B4 account/settings methods (including 11 in two more mixed classes). Nine additional isolated app Android classes contribute 28 identities, with WorkspaceUriHandler and MathBlockSelection held for B5. The proposed total is 1219 JVM and 124 Android source identities, with ten selected JVM invocations. Reviewed terminal Java sources and mixed Kotlin source bytes are locked, declared runnable methods exactly partition selected/held, and only selected FQCN.method literal filters are passed. Twenty-one held declarations and one disabled Java clipboard method are excluded and rejected if present in reports; no whole-class filter for the mixed classes. The actual fixed Gradle 9.6 offline harmless JVM fixture ran exactly four Java-contract/Kotlin-named JUnit3/4 method filters (space/hyphen included), with no unselected or disabled sentinel. It used precompiled public JVM methods because the local computer has a JRE not javac; no actual terminal/document Android Gradle tasks were run. External PDF corpus remains excluded.
A source manifest or local pure Kotlin harness is not complete Gradle evidence.

Review the complete local source census when considering enrollment of deferred
ordinary, Java terminal, transport, Android/platform, PDF or owner-overlap
classes. Markers are conservative triage, not proof that a test actually makes
a real provider request. Review whole classes and fixtures, use deterministic
synthetic inputs and exact identities, validate ordinary CI results. Never enable
an entire module merely to increase counts, count skipped assumptions as passes,
access real accounts/services/data or unapproved tool operations, or test a
protection bypass. Document unavailable fixtures explicitly as unverified.

## Outstanding optimized release runtime and in-place upgrade (HOLD)

These tests require explicit authorization, access to the intended ARM64 Android
15/16 test device(s) and approved existing artifacts. No such device/authorization
is supplied by this checklist. Do not install/uninstall, sign, publish, create
keys, access real user data/accounts or replace the user's working installation
with a differently signed test candidate to fill a gap.

Record each item tied to the actual immutable source/artifact and raw evidence.
Missing, skipped, mismatched or partial evidence stays HOLD:

| Evidence | Actual proof needed |
|---|---|
| Candidate identity | Exact outer commit, upstream, assembled source tree, build job/run, artifact SHA-256, package, version/code, actual ARM64 ABI, optimized release variant/config and associated build output. Distinguish Debug, nonMinifiedRelease and real release. |
| Authorized device | Approved test device/model, API, actual ABI, test profile and artifact. Use isolated synthetic data/fixtures, not the user's actual app data/credentials/models. |
| Optimized process | Successful install of approved artifact under its appropriate existing signing identity; cold/warm startup, foreground/background/resume, repeat startup, native initialization, normal synthetic functionality and crash/ANR monitoring. Capture actual process/exit/activity/log evidence; screenshots alone are insufficient. |
| Compatible signed upgrade | Separately approved predecessor and candidate, verified package and signing certificate fingerprint/compatible lineage and increasing version code; preserve approved synthetic baseline/backup. Actual in-place upgrade, launch, synthetic data/settings integrity, normal navigation/regression and crash/ANR evidence. No uninstall/reinstall substitute. A temporary signer cannot certify actual production signer continuity. |
| Review | Complete raw identity-linked JVM/device reports, actual optimized ARM64 runtime and upgrade evidence, failed/skipped cases/reasons, authorized synthetic screenshots only, independent review of same artifacts. |

Ordinary CI host regression and x86_64 Debug emulator evidence do not establish
ARM64 release runtime or signed upgrade. This checklist does not change formal
release gates or enable automatic signing/publication. #41 remains HOLD until
applicable runtime evidence and outstanding native regression scope are resolved.

Late admission correction: the recorded Google search trace method is expressly held pending provenance; no recorded events are read or run. The five ordinary literal methods use exact method filters. One new standalone ChatGPT ID-token normal test uses only a locally generated key, matching synthetic issuer/audience/nonce/subject and fixed clock; scalar and array audiences are verified. The narrow fixed-source host fixture ran this exact positive method body successfully in both default and -ea, without a real account or network. The former mixed ID-token test is still held and unchanged. Final counts remain 1219 JVM / 124 Android; the reviewed registry covers 19 Java and 11 mixed Kotlin sources, including 53 selected mixed identities and 21 held identities. These source identities and narrow host evidence are not full Android/Gradle CI passes.

B5 combined ordinary regression enlargement: the 1219/124 B4 source identities remain intact. The initial B5 set adds 544 JVM and 24 Android identities in total, of which the reviewed native inventory admits 289 ordinary original JVM and 10 Android identities, plus 17 new standalone normal positive methods. The additional 119 overlapping native owner identities are already included, not counted twice. The ten new fixture source files retain their exact separately reviewed bytes and narrow local results. The 44 reviewed method-source records preserve literal method filters, including a comma in an ordinary Kotlin name; 14 additional mixed records are hash-bound to their complete declared source partitions. The workspace Debug report root is required. The 63 held original methods remain unchanged and excluded (including the recorded Google search trace method). The deterministic ordinary Claude cancellation-ordering regression adds one further JVM identity; four additional ordinary in-memory native lifecycle/cancellation regression methods then bring the selected report identities to 1768 JVM and 148 Android. The reference consistency correction adds eight ordinary host metadata methods and two upstream app completion-provider methods. One additional ordinary app UI test checks settings-only custom font restoration, and one host Android test records isolated SDK text-count timing boundaries. The current selection is 1778 JVM and 150 Android; the new Android tests and timing samples have not yet run. Source enumeration and existing narrow local results are not a full combined Gradle or Android pass, nor evidence of physical remote workspace isolation, optimized ARM64 runtime, or compatible signed upgrade. The latter evidence remains HOLD.

Task 2 / 1 candidate source-only addition: 22 ordinary AI identities for exact virtual-time retry, same-turn/tool/usage/credential ownership, real decoders and terminal local interceptor; current source gate 1800 JVM / 150 Android. Prior CI evidence and all 63 held boundaries remain unchanged; candidate CI still required.

Task 2 / 2 source-only candidate: add 28 ordinary JVM and 2 Android identities for safe insertion, selected history and queue receipt ownership, and actual provider request role ordering. Exact current source gate 1828 JVM / 152 Android; old 1800/150 and 63 held preserved. Real Android and full candidate CI remain pending.

Task 2 / 3 source-only candidate: add 19 app JVM routing identities, 3 AI request-shape identities and 2 Android picker identities. Exact current source gate 1850 JVM / 154 Android; prior 1828/152 and all 63 held preserved. Local metadata/request construction uses no real service; device UI awaits candidate CI.

Task 2 / 4 metadata fallback: 2 host JVM and 1 app JVM identities added (1853 JVM / 154 Android; 160 Python and 63 held unchanged). The five routes and their order are covered by ordinary literal and in-process HTTP fixtures; no real proxy, APK download, or physical device test. The original update recovery and 25 supplemental/Play zero-request contracts retain all identities. Full candidate CI remains pending.
