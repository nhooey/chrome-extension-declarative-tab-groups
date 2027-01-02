(ns package
  "Assembles the Nix package layout (`spec/layout.json`) for `packages.clj` or
  `packages.clj-native`: `bin/declarative-tab-groups`,
  `libexec/declarative-tab-groups-host`, `share/declarative-tab-groups/extension`,
  and `share/declarative-tab-groups/native-messaging-host`."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [clojure.data.json :as cjson]
            [dtg.command.layout :as layout]))

(defn- default-extension-dir []
  (cond
    (fs/exists? "dist/clj/extension") "dist/clj/extension"
    (fs/exists? "dist/extension") "dist/extension"
    :else "spec/public"))

(defn lay-out-package!
  "Writes the complete package tree into `out-dir` from `:program` (and optional
  `:host-program` and `:extension-dir`)."
  [{:keys [out program host-program extension-dir]}]
  (when (or (nil? out) (nil? program))
    (throw (ex-info "usage: package --out <dir> --program <executable> [--host-program <executable>] [--extension-dir <dir>]"
                    {:out out :program program})))
  (let [out-abs (str (fs/absolutize out))
        at (fn [rel] (str (fs/path out-abs rel)))
        host-prog (or host-program program)
        ext-src (or extension-dir (default-extension-dir))
        ext-dst (at (get layout/package-layout "extension"))
        programs [{:src program
                   :file (get layout/package-layout "command")
                   :link (get layout/package-layout "commandLink")}
                  {:src host-prog
                   :file (get layout/package-layout "host")
                   :link (get layout/package-layout "hostLink")}]
        manifest-dst (at layout/package-host-manifest)
        host-link-abs (at (get layout/package-layout "hostLink"))]
    (fs/create-dirs (fs/parent ext-dst))
    (fs/copy-tree ext-src ext-dst {:replace-existing true})

    (doseq [{:keys [src file link]} programs]
      (let [file-dst (at file)
            link-dst (at link)
            rel-target (str (fs/relativize (fs/parent link-dst) file-dst))]
        (fs/create-dirs (fs/parent file-dst))
        (fs/copy src file-dst {:replace-existing true})
        (fs/set-posix-file-permissions file-dst "rwxr-xr-x")
        (fs/create-dirs (fs/parent link-dst))
        (fs/delete-if-exists link-dst)
        (fs/create-sym-link link-dst rel-target)))

    (fs/create-dirs (fs/parent manifest-dst))
    (spit manifest-dst
          (str (cjson/write-str (layout/host-manifest host-link-abs)
                                :indent true
                                :escape-slash false)
               "\n"))
    out-abs))

(defn -main [& raw-args]
  (let [{:keys [opts args]} (cli/parse-args raw-args
                                            {:spec {:out {}
                                                    :program {}
                                                    :host-program {}
                                                    :extension-dir {}}
                                             :restrict true})
        out-dir (or (:out opts) (first args))]
    (lay-out-package! (assoc opts :out out-dir))))
