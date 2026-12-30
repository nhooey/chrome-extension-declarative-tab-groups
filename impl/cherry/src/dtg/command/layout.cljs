(ns dtg.command.layout
  "Pure package and user symlink layout constants loaded from spec/layout.json."
  (:require ["../spec_data.mjs" :as spec-data]
            [clojure.string :as str]
            [dtg.host.guard :as guard]))

(def ^:private layout-map (js->clj (.-layout spec-data)))
(def ^:private pkg-json-map (js->clj (.-packageJson spec-data)))

(def version (get pkg-json-map "version"))
(def package-layout (get layout-map "package"))
(def home-layout (get layout-map "home"))

(def host-manifest-file
  (str guard/native-host-name ".json"))

(def package-host-manifest
  (str (get package-layout "hostManifests") "/" host-manifest-file))

(defn package-root-of
  "Derives the Nix/installed package root from the command's realpath, or nil."
  [entry]
  (let [suffix (str "/" (get package-layout "command"))]
    (when (str/ends-with? entry suffix)
      (subs entry 0 (- (count entry) (count suffix))))))

(defn host-manifest
  "Builds the Chrome/Brave native-messaging host manifest JSON map for `host-path`."
  [host-path]
  (array-map
   "name" guard/native-host-name
   "description" "declarative-tab-groups: relays requests between a Unix socket and the extension"
   "path" host-path
   "type" "stdio"
   "allowed_origins" [guard/extension-origin]))
