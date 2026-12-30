(ns dtg.command.layout
  "Package file layout and native-messaging host manifest structure driven by
  `spec/layout.json` and `spec/identity.json`."
  (:require [clojure.string :as str]
            [dtg.host.guard :as guard]
            [dtg.host.spec :refer [inline-layout]]))

(set! *warn-on-reflection* true)

(def layout-spec (inline-layout))

(def package-layout (get layout-spec "package"))
(def home-layout (get layout-spec "home"))

(def ^String host-manifest-file
  (str guard/native-host-name ".json"))

(def ^String package-host-manifest
  (str (get package-layout "hostManifests") "/" host-manifest-file))

(defn package-root-of
  "Derives the package root directory from the command's resolved `realpath`,
  returning nil when running outside an installed package layout."
  [^String entry]
  (when (string? entry)
    (let [suffix (str "/" (get package-layout "command"))]
      (when (str/ends-with? entry suffix)
        (subs entry 0 (- (count entry) (count suffix)))))))

(defn host-manifest
  "Builds the Chrome/Brave native-messaging host manifest map for `host-path`."
  [host-path]
  (array-map
   "name" guard/native-host-name
   "description" "declarative-tab-groups: relays requests between a Unix socket and the extension"
   "path" host-path
   "type" "stdio"
   "allowed_origins" [guard/extension-origin]))
