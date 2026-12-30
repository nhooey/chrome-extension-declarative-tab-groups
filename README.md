# declarative-tab-groups

A Manifest V3 Google Chrome and Brave extension, a native-messaging host, and a CLI (`declarative-tab-groups`) that let local programs inspect and declaratively reconcile browser windows, tab groups, and tabs over protocol `2` without taking focus, on macOS.
The extension also includes a toolbar-opened command console (`console.html`) that records command history, highlights affected tabs, and lets you dry-run, copy, edit, or re-run any request interactively.

A local program can invoke the CLI or talk directly to the native host over its Unix socket using [the protocol](docs/protocol.md).

## What it guarantees

- **Never takes focus:** no window is ever raised or focused, and no tab is ever activated or highlighted.
  `windows.update`, `tabs.highlight`, and `active`/`highlighted` tab mutations are absent from the extension's narrowed Chrome interface.
- **Google Chrome and Brave only:** the extension does nothing in any other browser (such as Edge or plain Chromium), and each host serves its own per-instance socket (`<browser>-<pid>.sock` under `hosts/`), so multiple Chrome profiles and Brave instances coexist cleanly; see [the browser guards](#the-browser-guards).
- **Atomic preconditions and safe drift handling:** `apply` evaluates top-level `require` rules and per-change `when` predicates (using strict, `eval`-free JsonLogic) against a single observed browser snapshot before executing any mutation, with configurable `abort` vs `skip` mismatch policies and `--dry-run`.
- **Unsubmitted forms are kept:** before closing or discarding a tab (unless `force: true` is set), the extension checks every frame for typed, unsubmitted form input and skips tabs that hold unsaved text.
- **No synthetic placeholder tabs:** the extension never injects status or empty pages into your tab groups; command observability lives in the toolbar-opened command console instead.

## Requirements

- macOS.
- Google Chrome 126 or later (stable) and/or Brave (stable).
- Nix, with flakes, to build and install the package.

## Installing

The package holds the command (`bin/declarative-tab-groups`), the native host (`libexec/declarative-tab-groups-host`), the host's manifest, and the unpacked extension.
Installing links them for the user:

- **Native-messaging host manifests:** linked into `~/Library/Application Support/Google/Chrome/NativeMessagingHosts/` and `~/Library/Application Support/BraveSoftware/Brave-Browser/NativeMessagingHosts/`.
- **Unpacked extension:** linked at `${XDG_DATA_HOME:-~/.local/share}/declarative-tab-groups/extension`, a stable path that survives package updates.

Then load the extension once by hand in Chrome and/or Brave as [Loading the extension](#loading-the-extension) describes.

### With Home Manager

Add the flake as an input, import its module, and enable it:

```nix
{
  inputs.declarative-tab-groups.url = "github:nhooey/chrome-extension-declarative-tab-groups";

  # In the Home Manager configuration:
  imports = [ inputs.declarative-tab-groups.homeManagerModules.default ];
  programs.declarative-tab-groups.enable = true;
}
```

The module installs the command in `home.packages` and creates the links through `home.file`.
`programs.declarative-tab-groups.package` selects an alternate package build (`.#ts`, `.#clj`, `.#clj-native`, or `.#cherry`; see [implementations](docs/implementations.md)), and the module asserts that the system is macOS.

### Without Home Manager

Install the package into a Nix profile (append `#clj`, `#clj-native`, or `#cherry` to select an alternate track), preview what `install` will do, then run it:

```sh
nix profile install github:nhooey/chrome-extension-declarative-tab-groups
declarative-tab-groups install --dry-run
declarative-tab-groups install
```

`install` locates the package's files from the command's own location rather than `PATH`.
It creates missing directories with mode `u=rwx,go=rx`, updates links it created previously, and leaves existing correct links untouched.
If any target path holds a foreign file, directory, or symlink (such as one managed by Home Manager), it reports the path, changes nothing, and exits `1`.
Re-run `declarative-tab-groups install` after updating the package to repoint the links to the new Nix store path.

### Loading the extension

Once, in Google Chrome and/or Brave:

1. Open `chrome://extensions` (or `brave://extensions`).
2. Enable **Developer mode** at the top right.
3. Click **Load unpacked** and select `~/.local/share/declarative-tab-groups/extension` (or the same path under `$XDG_DATA_HOME` when set; press Command-Shift-G in the file dialog to type the path).
4. Optionally, for `file://` URLs, open the extension's **Details** and enable **Allow access to file URLs**; while off, any `apply` referencing a `file://` URL fails with `invalid-request` before mutating anything.

The extension's fixed ID is `hgooabdnifmafojdaabifdnombnflfii`.
Within about 30 seconds the extension connects to the host, and `declarative-tab-groups status` (or `declarative-tab-groups status --browser brave`) responds.

## Using the command

`declarative-tab-groups` sends one protocol `2` request to the host's Unix socket, waits up to 130 seconds for the response, and prints it.
Pass `--json` to print the raw JSON response line as sent by the host (or the synthetic `not-connected` failure when no host answers).
`declarative-tab-groups <command> --help` prints detailed usage for each subcommand.

Query the browser tree with depth truncation, field projection, and JsonLogic filters:

```sh
declarative-tab-groups query --depth groups --json
declarative-tab-groups query --depth tabs --include-tab-fields id,url,title,discarded,lastAccessed --where '{"tab":{"and":[{"!":{"var":"tab.active"}},{"!":{"var":"tab.discarded"}}]}}' --json
```

Apply declarative changes from a file or standard input, with optional `--dry-run`, `--mode`, `--on-mismatch`, `--caller`, and `--reason`:

```sh
declarative-tab-groups apply --from changes.json --mode patch --on-mismatch abort --dry-run --json
printf '%s\n' '{"changes":[{"kind":"tab","id":42,"to":{"discarded":true}}]}' | declarative-tab-groups apply --from - --caller sweeper --reason 'Discard idle tab' --json
```

Check connectivity and versions of the CLI, extension, and browser (`status` is shorthand for `query --depth meta`; pass `--browser`, `--pid`, or `--socket` only when multiple instances are connected):

```sh
declarative-tab-groups status
declarative-tab-groups status --browser brave
```

Inspect running Chromium-family windows, wake a browser without taking focus, or bring a matching tab to the front via AppleScript (works even without the extension installed):

```sh
declarative-tab-groups which --list --urls
declarative-tab-groups which resolve --app "Google Chrome"
declarative-tab-groups wake --app "Google Chrome" --mode window
declarative-tab-groups focus https://github.com/owner/repo/pull/12
```

Reconcile a review queue (EDN or JSON) into a named tab group via protocol `2` `query` and `apply` without taking focus:

```sh
declarative-tab-groups review-queue --no-fetch --group Review queue.json
```

| Exit status | Meaning                                                                                                                                                                                                                                                                    |
| ----------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 0           | Success.                                                                                                                                                                                                                                                                   |
| 1           | Failure: the request failed (including `precondition-failed`), with `error.code` and `error.message` on standard error; or `install` refused a path that holds something else, changing nothing; or a step of `install` or `uninstall` failed; or the system is not macOS. |
| 2           | Usage error: a bad option, argument, or JSON payload, an unusable socket path, or a `HOME` that is not an absolute path.                                                                                                                                                   |
| 3           | `apply` succeeded, but skipped one or more tabs that hold an unsubmitted form.                                                                                                                                                                                             |
| 4           | Not connected: no host listens on the socket, none answers within 130 seconds, or the host has no connection to the extension.                                                                                                                                             |

## Using the protocol from another program

Any local program can connect directly to a live host's Unix socket under `${XDG_STATE_HOME:-$HOME/.local/state}/declarative-tab-groups/hosts/<browser>-<pid>.sock` (or `$DECLARATIVE_TAB_GROUPS_SOCKET` when set) and exchange newline-delimited JSON protocol `2` requests and responses.
[The protocol reference](docs/protocol.md) specifies the complete `query` and `apply` schemas, field registries, JsonLogic operators, mismatch policies, and error codes.

## The command console UI

Clicking the extension's toolbar icon opens (or focuses) the dedicated `console.html` tab.
It provides two workspace views:

- **Activity feed and command editor:** shows every recent `query` and `apply` invocation (up to 200 entries persisted in `chrome.storage.local`, newest first) with caller/reason provenance, status badges, duration, affected tab links, `Reopen` links for closed tabs, collapsible raw JSON, and one-click `Re-run`, `Dry-run`, `Edit copy`, `Copy JSON`, and `Copy CLI` actions, alongside a CodeMirror 6 JSON editor with live protocol `2` validation and starter templates.
- **Live tree inspector:** runs `query` at `depth: "tabs"` to browse the live `{ Window -> Group | Tab }` hierarchy with state badges (`active`, `discarded`, `frozen`, `pinned`, `audible`, idle age) and click-to-insert `apply` snippets for any window, group, or tab.

## The host and browser guards

Google Chrome or Brave launches `libexec/declarative-tab-groups-host` when the extension connects, and the host relays requests between its per-instance Unix socket and the extension's native-messaging port.
Three checks keep unsupported browsers out:

- **Extension brand guard:** the service worker inspects `navigator.userAgentData.brands` at startup and remains inert unless the list names Google Chrome or Brave.
- **Host executable and origin guard:** the host verifies that its parent process executable is stable Google Chrome (`.../Google Chrome.app/Contents/MacOS/Google Chrome`) or stable Brave (`.../Brave Browser.app/Contents/MacOS/Brave Browser`) and that the caller origin matches this extension's ID; otherwise it sends `{ "hello": { "refused": "unsupported-browser" } }` and exits.
- **Install targets:** `install` and the Home Manager module only touch Google Chrome's and Brave's native-messaging host directories.

## Troubleshooting `status`

`declarative-tab-groups status` exits `0` only when the CLI, socket, native host, and extension are all connected.
Otherwise it exits `4` with a `not-connected` message:

- **`no host answers on <socket>`:** no live host is bound; verify Chrome or Brave is running, `declarative-tab-groups install --dry-run` shows `keep link`, and the unpacked extension is enabled at `chrome://extensions`.
- **`the host at <socket> did not answer within 130 seconds`:** a host accepted the request but timed out waiting on the extension.
- **`Chrome closed the connection to the extension before it answered`:** the browser terminated the native port mid-request.

## Uninstalling

Without Home Manager, remove the symlinks:

```sh
declarative-tab-groups uninstall --dry-run
declarative-tab-groups uninstall
```

`uninstall` removes symlinks owned by this package and leaves foreign files untouched; remove the extension card in `chrome://extensions` and uninstall the Nix profile entry with `nix profile remove`.
With Home Manager, set `programs.declarative-tab-groups.enable = false`, switch, and remove the extension in Chrome or Brave.

## Checks by hand

Automated tests exercise the extension against an in-memory Chrome fake and run the host and CLI as real processes, while [checks by hand](docs/checks-by-hand.md) lists behaviors that require a live browser.
