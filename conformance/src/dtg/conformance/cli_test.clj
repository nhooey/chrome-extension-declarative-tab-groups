(ns dtg.conformance.cli-test
  "Black-box CLI conformance suite parameterized by (:package-dir *config*)."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dtg.conformance.config :as cfg]
            [dtg.conformance.unix-socket :as us]))

(defn- run-cli
  [args & {:keys [in env]}]
  (let [cmd (into [(cfg/package-bin)] args)
        opts (cond-> {:out :string :err :string :continue true}
               (some? in) (assoc :in in)
               (some? env) (assoc :extra-env env))]
    (apply p/shell opts cmd)))

(deftest help-and-version-test
  (let [pkg-json (cfg/read-json-file (cfg/repo-file "package.json"))
        help-res (run-cli ["--help"])
        ver-res (run-cli ["--version"])]
    (is (= 0 (:exit help-res)) (:err help-res))
    (is (str/includes? (:out help-res) "query"))
    (is (str/includes? (:out help-res) "apply"))
    (is (= 0 (:exit ver-res)) (:err ver-res))
    (is (= (str "declarative-tab-groups " (get pkg-json "version")) (str/trim (:out ver-res))))))

(deftest query-and-apply-roundtrip-test
  (let [dir (us/short-temp-dir)
        sock (str (fs/path dir "h.sock"))
        seen (atom [])
        server (us/start-mock-server
                sock
                (fn [req]
                  (swap! seen conj req)
                  (case (get req "command")
                    "query"
                    {"protocol" 2
                     "ok" true
                     "command" "query"
                     "capturedAt" 1000
                     "extension" "0.2.0"
                     "browser" {"name" "Google Chrome" "version" "131.0.0.0"}
                     "windows" []}

                    "apply"
                    (if (get req "dryRun")
                      {"protocol" 2
                       "ok" true
                       "command" "apply"
                       "dryRun" true
                       "applied" []
                       "unchanged" []
                       "skipped" []
                       "failed" []
                       "loading" 0}
                      {"protocol" 2
                       "ok" true
                       "command" "apply"
                       "dryRun" false
                       "applied" []
                       "unchanged" []
                       "skipped" [{"index" 0
                                   "kind" "tab"
                                   "id" 10
                                   "reason" "unsubmitted-form"
                                   "message" "tab 10 holds an unsubmitted form"}]
                       "failed" []
                       "loading" 0}))))]
    (try
      (testing "query forwards projection and provenance"
        (let [res (run-cli ["query" "--depth" "tabs" "--include-tab-fields" "id,url"
                            "--caller" "test" "--reason" "check" "--json"]
                           :env {"DECLARATIVE_TAB_GROUPS_SOCKET" sock})
              req (first @seen)]
          (is (= 0 (:exit res)) (:err res))
          (is (= "query" (get req "command")))
          (is (= "tabs" (get req "depth")))
          (is (= ["id" "url"] (get-in req ["fields" "tab" "include"])))
          (is (= {"caller" "test" "reason" "check"} (get req "meta")))
          (is (= true (get (json/parse-string (:out res) false) "ok")))))

      (testing "apply --from - dry-run exits 0"
        (reset! seen [])
        (let [payload (json/generate-string {"changes" []})
              res (run-cli ["apply" "--from" "-" "--dry-run"
                            "--mode" "patch" "--on-mismatch" "skip" "--json"]
                           :in payload
                           :env {"DECLARATIVE_TAB_GROUPS_SOCKET" sock})
              req (first @seen)]
          (is (= 0 (:exit res)) (:err res))
          (is (= true (get req "dryRun")))
          (is (= "patch" (get req "mode")))
          (is (= "skip" (get req "onMismatch")))))

      (testing "apply --from <file> with unsubmitted-form skip exits 3"
        (let [f (str (fs/path dir "apply.json"))]
          (spit f (json/generate-string {"changes" [{"kind" "tab" "id" 10 "to" {"discarded" true}}]}))
          (let [res (run-cli ["apply" "--from" f "--json"]
                             :env {"DECLARATIVE_TAB_GROUPS_SOCKET" sock})]
            (is (= 3 (:exit res)) (:err res)))))

      (testing "status sends query --depth meta"
        (reset! seen [])
        (let [res (run-cli ["status"] :env {"DECLARATIVE_TAB_GROUPS_SOCKET" sock})]
          (is (= 0 (:exit res)) (:err res))
          (is (= "meta" (get (first @seen) "depth")))
          (is (str/includes? (:out res) "Google Chrome"))))
      (finally
        ((:close server))
        (fs/delete-tree dir)))))

(deftest exit-codes-and-errors-test
  (let [dir (us/short-temp-dir)
        missing (str (fs/path dir "missing.sock"))
        stale (us/create-stale-socket (str (fs/path dir "stale.sock")))]
    (try
      (testing "usage errors exit 2"
        (is (= 2 (:exit (run-cli ["--unknown-flag"]
                                 :env {"DECLARATIVE_TAB_GROUPS_SOCKET" missing}))))
        (is (= 2 (:exit (run-cli ["set" "foo"]
                                 :env {"DECLARATIVE_TAB_GROUPS_SOCKET" missing})))))

      (testing "missing and stale sockets exit 4"
        (is (= 4 (:exit (run-cli ["query" "--depth" "meta"]
                                 :env {"DECLARATIVE_TAB_GROUPS_SOCKET" missing}))))
        (is (= 4 (:exit (run-cli ["query" "--depth" "meta"]
                                 :env {"DECLARATIVE_TAB_GROUPS_SOCKET" stale})))))

      (testing "not-connected response exits 4"
        (let [nc-sock (str (fs/path dir "nc.sock"))
              server (us/start-mock-server
                      nc-sock
                      (fn [_]
                        {"protocol" 2
                         "ok" false
                         "error" {"code" "not-connected" "message" "gone"}}))]
          (try
            (is (= 4 (:exit (run-cli ["query" "--depth" "meta"]
                                     :env {"DECLARATIVE_TAB_GROUPS_SOCKET" nc-sock}))))
            (finally
              ((:close server))))))
      (finally
        (fs/delete-tree dir)))))

(deftest install-dry-run-test
  (when (= "Mac OS X" (System/getProperty "os.name"))
    (let [dir (us/short-temp-dir)
          fake-home (str (fs/path dir "home"))
          res (run-cli ["install" "--dry-run"]
                       :env {"HOME" fake-home "XDG_DATA_HOME" ""})]
      (try
        (is (= 0 (:exit res)) (:err res))
        (is (str/includes? (:out res) (str "-> " (cfg/package-host-manifest-dir))))
        (is (str/includes? (:out res) (str "-> " (cfg/package-ext-dir))))
        (is (not (fs/exists? fake-home)))
        (finally
          (fs/delete-tree dir))))))

(deftest plugin-dispatch-test
  (let [dir (us/short-temp-dir)
        plugin-file (str (fs/path dir "declarative-tab-groups-demo"))
        shadow-file (str (fs/path dir "declarative-tab-groups-status"))]
    (try
      (spit plugin-file
            "#!/bin/sh\nprintf 'args=%s|bin=%s\\n' \"$*\" \"$DECLARATIVE_TAB_GROUPS_BIN\"\nexit 7\n")
      (fs/set-posix-file-permissions plugin-file "rwxr-xr-x")
      (spit shadow-file "#!/bin/sh\necho SHADOWED\nexit 99\n")
      (fs/set-posix-file-permissions shadow-file "rwxr-xr-x")

      (testing "unknown valid subcommand dispatches to declarative-tab-groups-<name> on PATH"
        (let [res (run-cli ["demo" "--flag" "val"]
                           :env {"PATH" (str dir ":" (System/getenv "PATH"))})]
          (is (= 7 (:exit res)) (:err res))
          (is (str/includes? (:out res) "args=--flag val|bin="))
          (is (not (str/ends-with? (str/trim (:out res)) "|bin=")))))

      (testing "built-in subcommands cannot be shadowed by PATH plugins"
        (let [res (run-cli ["status" "--help"]
                           :env {"PATH" (str dir ":" (System/getenv "PATH"))})]
          (is (= 0 (:exit res)) (:err res))
          (is (str/includes? (:out res) "declarative-tab-groups status:"))
          (is (not (str/includes? (:out res) "SHADOWED")))))
      (finally
        (fs/delete-tree dir)))))
