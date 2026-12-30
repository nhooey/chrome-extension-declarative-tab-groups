(ns build-uberscript
  "Builds a standalone single-file Babashka multicall uberscript with a pinned
  `bb --config /dev/null` shebang that preserves `babashka.file` (`argv[0]`) and
  `realpath` resolution for `declarative-tab-groups install`."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.process :as p])
  (:import [java.lang ProcessHandle]))

(defn- default-bb-bin []
  (or (not-empty (System/getenv "BB_BIN"))
      (.orElse (.command (.info (ProcessHandle/current))) "bb")))

(defn- default-env-bin []
  (or (not-empty (System/getenv "ENV_BIN"))
      "/usr/bin/env"))

(defn build-uberscript!
  "Bundles `dtg.command.fast-entry` (pre-Malli `<30ms` fast path) followed by
  `dtg.main` and all required namespaces (including Malli) into `out-path` with
  a pinned `#!<env-bin> -S <bb-bin> --config /dev/null` shebang."
  [{:keys [out bb env-bin cp]}]
  (let [out-path (or out "dist/clj/programs/declarative-tab-groups.mjs")
        bb-bin (or bb (default-bb-bin))
        resolved-env (or env-bin (default-env-bin))
        classpath (or cp (System/getProperty "java.class.path"))
        tmp-dir (fs/create-temp-dir {:path "/tmp" :prefix "dtg-uberscript-"})
        raw-fast (str (fs/path tmp-dir "raw-fast.clj"))
        raw-uber (str (fs/path tmp-dir "raw-uberscript.clj"))]
    (try
      (p/shell {:out :string :err :string}
               bb-bin "--config" "/dev/null"
               "-cp" classpath
               "uberscript" raw-fast
               "-m" "dtg.command.fast-entry")
      (p/shell {:out :string :err :string}
               bb-bin "--config" "/dev/null"
               "-cp" classpath
               "uberscript" raw-uber
               "-m" "dtg.main")
      (fs/create-dirs (fs/parent out-path))
      (spit out-path
            (str "#!" resolved-env " -S " bb-bin " --config /dev/null\n"
                 (slurp raw-fast)
                 "\n"
                 (slurp raw-uber)))
      (fs/set-posix-file-permissions out-path "rwxr-xr-x")
      out-path
      (finally
        (fs/delete-tree tmp-dir)))))

(defn -main [& args]
  (let [{:keys [opts]} (cli/parse-args args {:spec {:out {}
                                                    :bb {}
                                                    :env-bin {}
                                                    :cp {}}
                                             :restrict true})]
    (build-uberscript! opts)))
