// The two checks the host makes before it serves: that its parent, the
// browser's main process, is Google Chrome or Brave, and that the extension
// calling it is this tool's. Pure predicates; `host.ts` looks up the parent.
//
// The parent check is what keeps other browsers out, and tells Google Chrome
// apart from Brave so each serves its own socket.

import { EXTENSION_ID } from "../extension/identity.ts";

/** The browsers this tool serves. */
export const BROWSERS = ["chrome", "brave"] as const;
export type Browser = (typeof BROWSERS)[number];

/** How the path of stable Google Chrome's main executable ends on macOS. */
export const GOOGLE_CHROME_EXECUTABLE_SUFFIX =
  "/Google Chrome.app/Contents/MacOS/Google Chrome";

/** How the path of stable Brave's main executable ends on macOS. */
export const BRAVE_EXECUTABLE_SUFFIX =
  "/Brave Browser.app/Contents/MacOS/Brave Browser";

/**
 * Which supported browser the parent's executable path, as `ps -o comm=`
 * prints it, belongs to, or null for any other browser or a failed lookup.
 */
export const browserFromExecutable = (path: string | null): Browser | null =>
  path === null
    ? null
    : path.endsWith(GOOGLE_CHROME_EXECUTABLE_SUFFIX)
      ? "chrome"
      : path.endsWith(BRAVE_EXECUTABLE_SUFFIX)
        ? "brave"
        : null;

/** The origin the browser passes the host when this tool's extension starts it. */
export const EXTENSION_ORIGIN = `chrome-extension://${EXTENSION_ID}/`;

/** Whether the host's first argument is exactly this tool's extension's origin. */
export const isExtensionOrigin = (argument: string | undefined): boolean =>
  argument === EXTENSION_ORIGIN;
