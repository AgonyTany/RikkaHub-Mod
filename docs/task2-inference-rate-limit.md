# Task 2 / 1: explicit inference-limit continuation

Main chat with an OpenAI-compatible key provider can keep the current model step
waiting when the server explicitly refuses admission with the message family
`Inference rate limit reached for this user; retry after <positive integer> seconds`.
Chat Completions and the normal key-based Responses endpoint are covered. This
does not change the separate ordinary network retry setting or its finite retry
budget; title, summary, approval-review, background generation, other providers
and account-based subscription endpoints do not opt in.

- A true HTTP 429 needs the exact rejection text in a pure raw body or an
  error-only envelope with one explicit detail and only recognized consistent
  classification fields. Unknown response metadata, content, another explanation,
  generic 429, hard-quota or authentication errors do not qualify.
- A statusless protocol error is eligible only as a complete first, exclusive
  error frame (no prior raw frame, event ID, mixed data, usage, tool, response or
  output metadata). A standalone HTTP 200 JSON error body must likewise consist
  only of an unambiguous explicit error envelope. Every level of the single
  error detail must have a consistent recognized classification and no non-null
  param; statusless errors retain their narrower protocol fields and no arrays.
  An accepted or partial
  response is not replayed by this rule, including metadata-only acceptance.
- Wait 31 seconds client-side after each qualifying rejection, sequentially
  until a response succeeds, the user cancels, or a different error returns to
  its existing policy. This is not a change to the server's limit. Never rotate
  to another key for these retries; retain the actual selected credential and
  route for the current step only. Verify the original POST and final effective
  response request carry that exact canonical URL and one matching Authorization
  header; any supplied lower-level network request must also match. A different
  URL/method/credential, duplicate header, prior response chain, cached response
  or missing proof does not qualify. Ordinary redirect and header behavior
  is unchanged, as is ordinary retry selection before a special rejection; a
  new model step has an independent selection.
- The existing request, same assistant message, completed tool results and
  request preparation remain in the current turn. Do not fabricate a completion,
  repeat completed work or count a rejected response as usage. Stop cancels the
  wait without another request. Existing normal error text remains unchanged;
  only the special wait receives its own visible 31-second status.

The added ordinary tests use virtual clocks, inert keys, literal protocol frames
and a terminal local HTTP interceptor that never performs external DNS or any
real service request. Actual preflight: 22 additional source identities; current
ordinary gate 1800 JVM, 150 Android, 160 existing Python. Local source-backed
suite evidence is not an Android build, physical test, CI or release result.
