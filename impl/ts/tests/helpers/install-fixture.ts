// Shared synthetic install paths, entries, and in-memory filesystem builder
// for `install` and `install-plan` unit tests.

import type { Files } from "../../src/command/install.ts";
import type { Entry } from "../../src/command/install-plan.ts";

export type InstallFixturePaths = {
  readonly home: string;
  readonly packageRoot: string;
  readonly hostFolder: string;
  readonly hostLink: string;
  readonly braveHostFolder: string;
  readonly braveHostLink: string;
  readonly dataFolder: string;
  readonly extensionLink: string;
  readonly entry: string;
  readonly hostManifest: string;
  readonly extension: string;
};

const HOST_MANIFEST_BASENAME = "io.github.nhooey.declarative_tab_groups.json";

export const installFixturePaths = (options: {
  readonly home?: string;
  readonly packageRoot: string;
}): InstallFixturePaths => {
  const home = options.home ?? "/home/u";
  const { packageRoot } = options;
  const hostFolder = `${home}/Library/Application Support/Google/Chrome/NativeMessagingHosts`;
  const braveHostFolder = `${home}/Library/Application Support/BraveSoftware/Brave-Browser/NativeMessagingHosts`;
  const dataFolder = `${home}/.local/share/declarative-tab-groups`;
  return {
    home,
    packageRoot,
    hostFolder,
    hostLink: `${hostFolder}/${HOST_MANIFEST_BASENAME}`,
    braveHostFolder,
    braveHostLink: `${braveHostFolder}/${HOST_MANIFEST_BASENAME}`,
    dataFolder,
    extensionLink: `${dataFolder}/extension`,
    entry: `${packageRoot}/lib/declarative-tab-groups/declarative-tab-groups.mjs`,
    hostManifest: `${packageRoot}/share/declarative-tab-groups/native-messaging-host/${HOST_MANIFEST_BASENAME}`,
    extension: `${packageRoot}/share/declarative-tab-groups/extension`,
  };
};

export const MISSING_ENTRY: Entry = { kind: "missing" };
export const FOLDER_ENTRY: Entry = { kind: "folder" };
export const OTHER_ENTRY: Entry = { kind: "other" };
export const linkEntry = (target: string): Entry => ({ kind: "link", target });

/** A file system seeded with the package files of `paths`, plus `initial`. */
export const createMemoryFiles = (
  paths: InstallFixturePaths,
  initial: readonly (readonly [string, Entry])[],
) => {
  const entries = new Map<string, Entry>([
    [paths.entry, OTHER_ENTRY],
    [paths.hostManifest, OTHER_ENTRY],
    [paths.extension, FOLDER_ENTRY],
    ...initial,
  ]);
  const changes: string[] = [];
  const lookAt = async (path: string): Promise<Entry> =>
    entries.get(path) ?? MISSING_ENTRY;
  const lookThrough = async (path: string): Promise<Entry> => {
    const entry = await lookAt(path);
    return entry.kind === "link" ? lookThrough(entry.target) : entry;
  };
  const files: Files = {
    realPath: async (path) => {
      const entry = await lookAt(path);
      return entry.kind === "link" ? entry.target : path;
    },
    lookAt,
    lookThrough,
    makeFolder: async (path) => {
      changes.push(`make-folder ${path}`);
      entries.set(path, FOLDER_ENTRY);
    },
    link: async (path, target) => {
      if (entries.has(path)) {
        throw new Error(`EEXIST: ${path}`);
      }
      changes.push(`link ${path} ${target}`);
      entries.set(path, linkEntry(target));
    },
    removeLink: async (path) => {
      changes.push(`remove-link ${path}`);
      entries.delete(path);
    },
  };
  return { files, changes, entries };
};
