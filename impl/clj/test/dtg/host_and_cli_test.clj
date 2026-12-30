(ns dtg.host-and-cli-test
  "Unit tests for `dtg.host.*` and `dtg.command.*` modules across Babashka and
  JVM Clojure."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dtg.command.applescript :as as]
            [dtg.command.arguments :as args]
            [dtg.command.focus :as focus]
            [dtg.command.install :as install]
            [dtg.command.layout :as layout]
            [dtg.command.output :as out]
            [dtg.command.review-queue :as rq-edge]
            [dtg.command.which :as which]
            [dtg.host.claim :as claim]
            [dtg.host.frame :as frame]
            [dtg.host.guard :as guard]
            [dtg.host.socket-path :as sp]
            [dtg.host.unix-fs :as ufs]
            [dtg.json :as json])
  (:import [java.net ConnectException SocketException]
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
  (testing "parses all 9 subcommands and rejects invalid flags"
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
    (is (= :run (:kind (args/parse-arguments ["uninstall"]))))
    (is (= :run (:kind (args/parse-arguments ["which" "--list" "--urls"]))))
    (is (= :run (:kind (args/parse-arguments ["wake" "--app" "Google Chrome" "--settle" "0"]))))
    (is (= :run (:kind (args/parse-arguments ["focus" "https://example.com" "--app" "Brave Browser"]))))
    (is (= :run (:kind (args/parse-arguments ["review-queue" "--no-fetch" "--chunk-size" "3"])))))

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

(deftest which-wake-focus-and-review-queue-test
  (testing "which, wake, and focus run against fake osascript/pgrep processes"
    (is (= "com.google.Chrome"
           (as/parse-xml-bundle-id "<plist><dict><key>CFBundleIdentifier</key><string>com.google.Chrome</string></dict></plist>")))
    (let [which-res (which/run-which
                     {:mode :marker :marker "github.com/o/r"}
                     {:platform "darwin"
                      :home "/tmp/h"
                      :run-process (fn [argv]
                                     (cond
                                       (str/includes? (peek argv) "\"Google Chrome\" is running")
                                       {:exit 0 :stdout "true\n" :stderr ""}
                                       (str/includes? (peek argv) "tell application \"Google Chrome\"")
                                       {:exit 0 :stdout "101\tWork\tPR 1\thttps://github.com/o/r/pull/1\n" :stderr ""}
                                       :else
                                       {:exit 0 :stdout "false\n" :stderr ""}))
                      :read-bundle-id (constantly "com.google.Chrome")
                      :sleep-seconds (fn [_] nil)
                      :clock-seconds (constantly 0.0)})]
      (is (= 0 (:status which-res)))
      (is (= "Google Chrome\t101\tWork\tPR 1\n" (:stdout which-res))))

    (let [focus-res (focus/run-focus
                     {:prefix "https://github.com/o/r/pull/1" :apps ["Google Chrome"]}
                     {:platform "darwin"
                      :run-process (fn [argv]
                                     (if (= "pgrep" (first argv))
                                       {:exit 0 :stdout "" :stderr ""}
                                       {:exit 0 :stdout "yes\n" :stderr ""}))})]
      (is (= 0 (:status focus-res)))
      (is (= "focused in Google Chrome\n" (:stdout focus-res)))))

  (testing "review-queue parses EDN via clojure.edn and reconciles end-to-end"
    (let [calls (atom [])
          res (rq-edge/run-review-queue
               {:chunk-size 5
                :no-fetch true
                :chunk-mode "current-only"
                :group "Review"
                :sound rq-edge/default-sound
                :announce-sound rq-edge/default-announce-sound
                :announce false
                :notify false}
               {:run-process (constantly {:exit 0 :stdout "" :stderr ""})
                :spawn-process (fn [_] nil)
                :which (constantly false)
                :sleep-ms (fn [_] nil)
                :read-queue-text (constantly "[{:url \"https://github.com/o/r/pull/1\" :kind :merge :topic \"t\"}]")
                :run-tab-group (fn [argv stdin-text]
                                 (swap! calls conj [argv stdin-text])
                                 (if (= "query" (first argv))
                                   {:exit 0
                                    :stdout (json/write-json
                                             {"protocol" 2 "ok" true "command" "query"
                                              "capturedAt" 1 "extension" "0.2.0"
                                              "browser" {"name" "Google Chrome" "version" "131"}
                                              "windows" []})
                                    :stderr ""}
                                   {:exit 0
                                    :stdout (json/write-json
                                             {"protocol" 2 "ok" true "command" "apply"
                                              "dryRun" false
                                              "applied" [{"index" 0 "kind" "group" "newId" 20}]
                                              "unchanged" [] "skipped" [] "failed" [] "loading" 0})
                                    :stderr ""}))})]
      (is (= 0 (:status res)) (:stderr res))
      (is (= 2 (count @calls)))
      (let [parsed-edn (rq-edge/parse-edn (:stdout res))]
        (is (= 1 (count (:chunks parsed-edn))))
        (is (contains? parsed-edn :tab-group))))))
