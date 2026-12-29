# The declarative-tab-groups protocol

A local program queries and reconciles Google Chrome or Brave windows, tab groups, and tabs by sending JSON requests to the native-messaging host over a Unix socket.
The `declarative-tab-groups` command speaks this protocol for you; this document is for any program speaking it directly.
It describes protocol `2`.

## Transport

- **Socket:** a Unix stream socket under `${XDG_STATE_HOME:-$HOME/.local/state}/declarative-tab-groups/hosts/<browser>-<pid>.sock`, in a folder only the user can enter.
  When `DECLARATIVE_TAB_GROUPS_SOCKET` is set, it names the socket's path directly.
- **Framing:** UTF-8 text, one JSON object per line each way, each line ended by `\n`.
- **Order:** each request line is answered by one response line, on the same connection, in the order sent.
  The extension serializes every `query` and `apply` request (from all socket clients and the command console) through a single FIFO queue, guaranteeing read-your-writes across pipelined commands.
- **Time:** the host answers every request within 120 seconds; a request the extension has not answered by then is answered with `internal`.
- **Size:** a request line is at most 1,000,000 bytes, without its `\n`.
  A longer line is answered with `invalid-request`, after responses to earlier requests, and the host closes the connection.

## Versions

Every request and every response carries `protocol: 2`.
A request or response with any other `protocol` fails with `unsupported-protocol`, carrying `protocol: 2` in the failure payload.

## Requests

Every request is one JSON object with these fields, plus the fields of its command:

| Field      | Type   | Meaning                                                                                                                                                        |
| ---------- | ------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `protocol` | number | `2`.                                                                                                                                                           |
| `command`  | string | `"query"` or `"apply"`.                                                                                                                                        |
| `meta`     | object | Optional human provenance: `{ "caller"?: string (1–64 chars), "reason"?: string (1–256 chars) }`, neither empty after trimming nor holding control characters. |

Validation runs in this order: line length → JSON syntax → `protocol` → `command` → unknown fields → missing fields → field types and semantic constraints.

## JsonLogic predicates

`query.where`, `apply.require`, and `change.when` accept a single JsonLogic 1.x rule or an array of rules (implicit `AND`).
Supported operators: `var`, `missing`, `missing_some`, `and`, `or`, `!`, `!!`, `if`, `===`, `!==`, `<`, `<=`, `>`, `>=`, `+`, `-`, `*`, `/`, `%`, `min`, `max`, `in`, `cat`, `substr`, `all`, `some`, and `none`.
Loose `==` and `!=` are rejected in favor of strict `===` and `!==`.
Rules are capped at depth `32` and `512` AST nodes, and `var` traverses own properties only (`Object.hasOwn`).

### `query`

Observes normal browser windows, tab groups, and tabs with deterministic ordering (windows by `id`, items by tab-strip `index`), applying JsonLogic filters, depth truncation, and field projection.

| Field        | Type    | Meaning                                                                                                                                                                                                       |
| ------------ | ------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `depth`      | string  | Optional: `"meta"`, `"windows"`, `"groups"`, or `"tabs"` (default `"tabs"`). `"meta"` omits `windows` and makes zero window/tab Chrome calls.                                                                 |
| `fields`     | object  | Optional `{ window?, group?, tab? }`, each holding either `{ include: [...] }` or `{ exclude: [...] }` (mutually exclusive). Requesting `"form"` in `fields.tab.include` triggers the unsubmitted-form check. |
| `where`      | object  | Optional `{ window?, group?, tab? }`, each a JsonLogic rule or rule list evaluated against `{ now, window, group, tab }` (`group` is `null` for ungrouped tabs).                                              |
| `pruneEmpty` | boolean | Optional; defaults to `true` when `where` filters a deeper level and `false` otherwise. Drops windows or groups with no matching descendants.                                                                 |

```json request
{
  "protocol": 2,
  "command": "query",
  "meta": { "caller": "tab-sweeper", "reason": "Find idle tabs over 30m" },
  "depth": "tabs",
  "fields": {
    "window": { "include": ["kind", "id", "focused"] },
    "group": { "include": ["kind", "id", "title", "color", "collapsed"] },
    "tab": {
      "include": [
        "kind",
        "id",
        "url",
        "title",
        "active",
        "discarded",
        "lastAccessed"
      ]
    }
  },
  "where": {
    "tab": [
      { "===": [{ "var": "tab.discarded" }, false] },
      {
        ">=": [
          { "-": [{ "var": "now" }, { "var": "tab.lastAccessed" }] },
          1800000
        ]
      }
    ]
  },
  "pruneEmpty": true
}
```

The success response:

```json response
{
  "protocol": 2,
  "ok": true,
  "command": "query",
  "capturedAt": 1798551200000,
  "extension": "0.1.0",
  "browser": { "name": "Brave", "version": "158.0.0.0" },
  "windows": [
    {
      "kind": "window",
      "id": 1265725144,
      "focused": false,
      "items": [
        {
          "kind": "group",
          "id": 901,
          "title": "Reading",
          "color": "blue",
          "collapsed": false,
          "tabs": [
            {
              "kind": "tab",
              "id": 43,
              "url": "https://example.com/",
              "title": "Example Domain",
              "active": false,
              "discarded": false,
              "lastAccessed": 1798540000000
            }
          ]
        }
      ]
    }
  ]
}
```

### `apply`

Reconciles a list of `window`, `group`, and `tab` changes against fresh observed browser state under the extension's single serialized queue.
The extension never focuses a window or activates a tab.

| Field         | Type          | Meaning                                                                                                                                                                            |
| ------------- | ------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `changes`     | array         | Ordered list of change objects (`kind`: `"window"`, `"group"`, or `"tab"`).                                                                                                        |
| `mode`        | string        | Optional default mode: `"patch"` (default, RFC 7396 merge patch) or `"replace"` (omitted mutable fields reset to defaults).                                                        |
| `onMismatch`  | string        | Optional default policy: `"skip"` (default) or `"abort"` (zero Chrome mutations when any upfront precondition fails).                                                              |
| `dryRun`      | boolean       | Optional (default `false`): evaluate preconditions, form checks, and semantic diff without mutating Chrome.                                                                        |
| `waitForLoad` | boolean       | Optional (default `false`): wait up to 30 seconds for newly opened tabs to finish loading.                                                                                         |
| `require`     | rule or array | Optional batch-level JsonLogic preconditions evaluated against `{ now, windows, byId: { window, group, tab } }`. Any failure aborts the entire `apply` with `precondition-failed`. |

Group colors use Chrome's palette: `grey`, `blue`, `red`, `yellow`, `green`, `pink`, `purple`, `cyan`, or `orange`.
Tab URLs must begin with `http://`, `https://`, or `file://` (requiring Chrome's "Allow access to file URLs" setting for `file://`).
Setting `to.discarded` accepts only `true`; `discard-tab` steps always execute last.

```json request
{
  "protocol": 2,
  "command": "apply",
  "meta": { "caller": "tab-sweeper", "reason": "Discard idle tab 43" },
  "mode": "patch",
  "onMismatch": "abort",
  "dryRun": false,
  "require": [{ "===": [{ "var": "byId.group.901.title" }, "Reading"] }],
  "changes": [
    {
      "kind": "tab",
      "id": 43,
      "when": [
        { "===": [{ "var": "tab.active" }, false] },
        { "===": [{ "var": "tab.discarded" }, false] },
        {
          ">=": [
            { "-": [{ "var": "now" }, { "var": "tab.lastAccessed" }] },
            1800000
          ]
        }
      ],
      "to": { "discarded": true }
    }
  ]
}
```

The success response:

```json response
{
  "protocol": 2,
  "ok": true,
  "command": "apply",
  "dryRun": false,
  "applied": [
    { "index": 0, "kind": "tab", "id": 43, "newId": 44, "detail": "discarded" }
  ],
  "unchanged": [],
  "skipped": [],
  "failed": [],
  "loading": 0
}
```

## Failures

Any request can be answered with a failure instead of its success response:

```json response
{
  "protocol": 2,
  "ok": false,
  "error": {
    "code": "precondition-failed",
    "message": "1 precondition failed; aborted with zero mutations",
    "mismatches": [
      {
        "scope": "change",
        "index": 0,
        "kind": "tab",
        "id": 43,
        "reason": "precondition-failed",
        "message": "when rule #2 evaluated to false",
        "failedRuleIndex": 2
      }
    ]
  }
}
```

### Error codes

| Code                   | Meaning                                                                                                  |
| ---------------------- | -------------------------------------------------------------------------------------------------------- |
| `invalid-request`      | Line exceeds size limit, is not valid JSON, or fails protocol `2` schema or JsonLogic validation.        |
| `unsupported-protocol` | Request or response `protocol` is missing or is not `2`.                                                 |
| `precondition-failed`  | A batch `require` rule or an `onMismatch: "abort"` change failed upfront validation; zero mutations ran. |
| `ambiguous-browser`    | More than one live browser host matches the command's target selector.                                   |
| `busy`                 | Chrome refused tab-strip edits during a drag past the retry window, or the service worker queue is full. |
| `not-connected`        | No host is connected to the extension or answered before the deadline.                                   |
| `unsupported-browser`  | The browser running the host or extension is neither Google Chrome nor Brave.                            |
| `internal`             | Unexpected internal failure or extension timeout.                                                        |

## The native-messaging envelope

The host and extension exchange length-prefixed native messages over Chrome's native-messaging port:

```json host-message
{ "hello": { "protocol": 2 } }
```

```json host-message
{ "hello": { "refused": "unsupported-browser" } }
```

```json host-message
{
  "id": "7",
  "request": { "protocol": 2, "command": "query", "depth": "meta" }
}
```

```json extension-message
{
  "id": "7",
  "response": {
    "protocol": 2,
    "ok": true,
    "command": "query",
    "capturedAt": 1798551200000,
    "extension": "0.1.0",
    "browser": { "name": "Google Chrome", "version": "158.0.8127.108" }
  }
}
```
