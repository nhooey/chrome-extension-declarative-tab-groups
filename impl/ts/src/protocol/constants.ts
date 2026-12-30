// Protocol `2` constants derived from the shared `spec/protocol-schema.json`
// registry so TypeScript and peer implementations share one source of truth.

import protocolSpec from "../../../../spec/protocol-schema.json" with { type: "json" };

/** The protocol this code speaks; a change that breaks a client raises it. */
export type ProtocolVersion = 2;
export const PROTOCOL_VERSION: ProtocolVersion =
  protocolSpec.protocolVersion as ProtocolVersion;

/**
 * The longest request line, in UTF-8 bytes without its newline. It leaves
 * room for the host's envelope under Chrome's cap of 1 MB (1,048,576
 * bytes) on a native message to the extension.
 */
export const MAX_REQUEST_LINE_BYTES: number = protocolSpec.maxRequestLineBytes;

/** Validates non-emptiness for a vocabulary array loaded from `spec/protocol-schema.json`. */
export const asNonEmpty = <T extends string>(
  items: readonly string[],
): readonly [T, ...T[]] => {
  if (items.length === 0) {
    throw new Error("protocol-schema.json vocabulary must not be empty");
  }
  return items as unknown as readonly [T, ...T[]];
};

export type Command = "query" | "apply";
export const COMMANDS = asNonEmpty<Command>(protocolSpec.commands);

export type ErrorCode =
  | "invalid-request"
  | "unsupported-protocol"
  | "precondition-failed"
  | "ambiguous-browser"
  | "busy"
  | "not-connected"
  | "unsupported-browser"
  | "internal";
export const ERROR_CODES = asNonEmpty<ErrorCode>(protocolSpec.errorCodes);

/** Chrome's tab group colours, as `chrome.tabGroups.Color` names them. */
export type Color =
  | "grey"
  | "blue"
  | "red"
  | "yellow"
  | "green"
  | "pink"
  | "purple"
  | "cyan"
  | "orange";
export const COLORS = asNonEmpty<Color>(protocolSpec.colors);

/** How a URL in `apply` may begin, compared in any ASCII case. */
export type UrlPrefix = "http://" | "https://" | "file://";
export const URL_PREFIXES = asNonEmpty<UrlPrefix>(protocolSpec.urlPrefixes);

/** Why the host will not serve, in its hello on the native-messaging port. */
export type Refusal = "unsupported-browser" | "socket-in-use";
export const REFUSALS = asNonEmpty<Refusal>(protocolSpec.refusals);
