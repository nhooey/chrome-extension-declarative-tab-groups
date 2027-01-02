(ns dtg.host-and-cli-test
  "Unit tests for `dtg.host.*` and `dtg.command.*` modules across Babashka and
  JVM Clojure."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dtg.command.arguments :as args]
            [dtg.command.install :as install]
            [dtg.command.layout :as layout]
            [dtg.command.output :as out]
            [dtg.command.plugin :as plugin]
            [dtg.command.run :as run]
            [dtg.host.claim :as claim]
            [dtg.host.frame :as frame]
            [dtg.host.guard :as guard]
            [dtg.host.socket-path :as sp]
            [dtg.host.unix-fs :as ufs]
            [dtg.json :as json])
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream]
           [java.net ConnectException SocketException]
           [java.nio ByteBuffer ByteOrder]
           [java.util Arrays]))

(deftest frame-roundtrip-and-bounds-test
  (testing "encodes and decodes chunked frames in LE and BE"
    (doseq [order ["LE" "BE"]]
      (let [f1 (frame/encode-frame {"hello" {"protocol" 2}} order)
            f2 (frame/encode-frame {"id" "1" "response" {"ok" true}} order)
            combined (byte-array (+ (alength f1) (alength f2)))
            _ (System/arraycopy f1 0 combined 0 (alength f1))
            _ (System/arraycopy f2 0 combined (alength f1) (alength f2))
            part1 (Arrays/copyOfRange combined 0 3)
            part2 (Arrays/copyOfRange combined 3 12)
            part3 (Arrays/copyOfRange combined 12 (alength combined))
            d1 (frame/decode-frames frame/initial-frame-state part1 order)
            d2 (frame/decode-frames (:state d1) part2 order)
            d3 (frame/decode-frames (:state d2) part3 order)]
        (is (empty? (:messages d1)))
        (is (nil? (:error d3)))
        (is (= 2 (count (:messages d3))))
        (is (= {"hello" {"protocol" 2}}
               (get (json/parse-json (first (:messages d3))) "value"))))))

  (testing "rejects oversized 4-byte frame header immediately"
    (let [hdr (-> (ByteBuffer/allocate 4)
                  (.order ByteOrder/LITTLE_ENDIAN)
                  (.putInt (unchecked-int (+ frame/max-frame-bytes 1)))
                  (.array))
          res (frame/decode-frames frame/initial-frame-state hdr "LE")]
      (is (some? (:error res)))
      (is (str/includes? (:error res) "over Chrome's limit")))))

(deftest guard-and-socket-path-test
  (testing "recognizes Chrome and Brave executables and extension origin"
    (is (= "chrome" (guard/browser-from-executable "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")))
    (is (= "brave" (guard/browser-from-executable "/Applications/Brave Browser.app/Contents/MacOS/Brave Browser")))
    (is (nil? (guard/browser-from-executable "/usr/bin/safari")))
    (is (true? (guard/extension-origin? guard/extension-origin)))
    (is (false? (guard/extension-origin? "chrome-extension://other/"))))

  (testing "validates socket paths, length limit, and folder metadata"
    (is (= {"browser" "chrome" "pid" 42}
           (sp/parse-instance-socket-name "chrome-42.sock")))
    (is (nil? (sp/parse-instance-socket-name "safari-42.sock")))
    (let [long-path (str "/" (apply str (repeat 90 "a")) ".sock")]
      (is (false? (get (sp/explicit-socket-path {} long-path) "ok"))))
    (is (nil? (sp/folder-problem "/tmp/d" {:directory? true :symbolic-link? false :uid 501 :mode 0700} 501)))
    (is (str/includes? (sp/folder-problem "/tmp/d" {:directory? true :symbolic-link? true :uid 501 :mode 0700} 501)
                       "not a folder"))
    (is (str/includes? (sp/folder-problem "/tmp/d" {:directory? true :symbolic-link? false :uid 502 :mode 0700} 501)
                       "belongs to another user"))
    (is (str/includes? (sp/folder-problem "/tmp/d" {:directory? true :symbolic-link? false :uid 501 :mode 0755} 501)
                       "entered by other users")))

  (testing "fail-safe exception classification defaults ambiguous errors to on-ambiguous"
    (is (= :refused (ufs/classify-connect-throwable (ConnectException. "Connection refused") :answered)))
    (is (= :gone (ufs/classify-connect-throwable (SocketException. "No such file or directory") :answered)))
    (is (= :answered (ufs/classify-connect-throwable (SocketException. "Permission denied") :answered)))))

(deftest claim-state-machine-test
  (testing "replaces stale socket and releases own claim when another host answers"
    (let [removed (atom [])
          closed (atom 0)
          busy-edge {:create-claim (constantly "/s.11111111.claim")
                     :list-claims (constantly ["/s.11111111.claim" "/s.22222222.claim"])
                     :probe-claim (constantly :answered)
                     :remove-claim #(swap! removed conj %)
                     :close-claim #(swap! closed inc)
                     :inspect-socket (constantly :socket)
                     :probe-socket (constantly :answered)
                     :remove-socket (constantly nil)
                     :bind-socket (constantly {:kind :bound})
                     :close-socket (constantly nil)}]
      (is (= {:kind :in-use} (claim/claim-socket busy-edge)))
      (is (= 1 @closed))
      (is (empty? @removed)))))

(deftest arguments-and-output-test
  (testing "parses built-in subcommands and rejects invalid flags"
    (is (= :help (:kind (args/parse-arguments ["--help"]))))
    (is (= :version (:kind (args/parse-arguments ["--version"]))))
    (is (= :usage-error (:kind (args/parse-arguments []))))
    (is (= :usage-error (:kind (args/parse-arguments ["set" "x"]))))
    (let [q (args/parse-arguments ["query" "--browser" "brave" "--depth" "tabs"
                                   "--include-tab-fields" "id,url" "--no-prune-empty"
                                   "--caller" "t" "--json"])]
      (is (= :run (:kind q)))
      (is (= "brave" (get-in q [:command :browser])))
      (is (= false (get-in q [:command :prune-empty])))
      (is (= {"tab" {"include" ["id" "url"]}} (get-in q [:command :fields]))))
    (let [a (args/parse-arguments ["apply" "--from" "-" "--dry-run" "--mode" "replace"])]
      (is (= :run (:kind a)))
      (is (= "-" (get-in a [:command :from])))
      (is (true? (get-in a [:command :dry-run]))))
    (is (= :run (:kind (args/parse-arguments ["install" "--dry-run"]))))
    (is (= :run (:kind (args/parse-arguments ["uninstall"])))))

  (testing "derives exit statuses 0, 1, 3, 4 and sanitizes control characters"
    (is (= "a\uFFFDb" (out/printable "a\u001bb")))
    (is (= 4 (out/exit-status {"protocol" 2 "ok" false "error" {"code" "not-connected" "message" "x"}})))
    (is (= 1 (out/exit-status {"protocol" 2 "ok" false "error" {"code" "invalid-request" "message" "x"}})))
    (is (= 3 (out/exit-status {"protocol" 2 "ok" true "command" "apply" "dryRun" false
                               "applied" [] "unchanged" []
                               "skipped" [{"index" 0 "kind" "tab" "reason" "unsubmitted-form" "message" "dirty"}]
                               "failed" [] "loading" 0})))))

(deftest install-plan-and-setup-test
  (let [pkg "/nix/store/abc-dtg"
        entry (str pkg "/" (get layout/package-layout "command"))
        mem-state (atom {entry {:kind :other}
                         (str pkg "/" layout/package-host-manifest) {:kind :other}
                         (str pkg "/" (get layout/package-layout "extension")) {:kind :folder}})
        mem-files {:real-path (fn [_] entry)
                   :look-at (fn [p] (get @mem-state p {:kind :missing}))
                   :look-through (fn [p]
                                   (let [e (get @mem-state p {:kind :missing})]
                                     (if (= :link (:kind e))
                                       (get @mem-state (:target e) {:kind :missing})
                                       e)))
                   :make-folder (fn [p] (swap! mem-state assoc p {:kind :folder}))
                   :link (fn [p t] (swap! mem-state assoc p {:kind :link :target t}))
                   :remove-link (fn [p] (swap! mem-state dissoc p))}
        io {:env {"HOME" "/var/empty/tester" "XDG_DATA_HOME" "/var/empty/tester/data"}
            :platform "darwin"
            :entry "/var/empty/tester/.nix-profile/bin/declarative-tab-groups"
            :files mem-files}]
    (is (= pkg (layout/package-root-of entry)))
    (let [r1 (install/run-setup {:command "install" :dry-run false} io args/usage-text)]
      (is (= 0 (:status r1)) (:stderr r1))
      (is (str/includes? (:stdout r1) "Load unpacked")))
    (let [r2 (install/run-setup {:command "install" :dry-run false} io args/usage-text)]
      (is (= 0 (:status r2)))
      (is (str/starts-with? (:stdout r2) "keep link ")))
    (let [r3 (install/run-setup {:command "uninstall" :dry-run false} io args/usage-text)]
      (is (= 0 (:status r3)))
      (is (str/starts-with? (:stdout r3) "remove link ")))))

(deftest plugin-discovery-and-dispatch-test
  (testing "validates plugin names and dispatches unknown valid commands to resolved plugins"
    (is (true? (plugin/valid-plugin-name? "focus")))
    (is (true? (plugin/valid-plugin-name? "review-queue")))
    (is (false? (plugin/valid-plugin-name? "-flag")))
    (is (false? (plugin/valid-plugin-name? "bad/path")))
    (is (= "declarative-tab-groups-focus" (plugin/plugin-executable-name "focus")))
    (let [calls (atom [])
          out-buf (ByteArrayOutputStream.)
          err-buf (ByteArrayOutputStream.)
          code (run/run-command
                {:args ["focus" "https://example.com"]
                 :env {"PATH" "/custom/bin"}
                 :platform "darwin"
                 :entry "/opt/bin/declarative-tab-groups"
                 :stdin (ByteArrayInputStream. (byte-array 0))
                 :stdout out-buf
                 :stderr err-buf
                 :deadline-ms run/response-deadline-ms
                 :find-plugin (fn [name path-env]
                                (when (and (= name "focus") (= path-env "/custom/bin"))
                                  "/custom/bin/declarative-tab-groups-focus"))
                 :run-plugin (fn [exe sub-args env entry]
                               (swap! calls conj [exe sub-args (get env "PATH") entry])
                               9)})]
      (is (= 9 code))
      (is (= [["/custom/bin/declarative-tab-groups-focus"
               ["https://example.com"]
               "/custom/bin"
               "/opt/bin/declarative-tab-groups"]]
             @calls)))))
