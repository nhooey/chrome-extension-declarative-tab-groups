(ns dtg.command.which
  "`which` and `wake` subcommands: inspect running Chromium-family browser
  windows via AppleScript, resolve app names/paths to supported bundle IDs, and
  wake a browser without taking focus (macOS only)."
  (:require [clojure.string :as str]
            [dtg.command.applescript :as as]
            [dtg.command.output :as out]
            [dtg.host.socket-path :as sp]
            [dtg.host.unix-fs :as ufs]
            [dtg.json :as json]))

(set! *warn-on-reflection* true)

(def bundle-id-entries
  [["com.google.Chrome" "Google Chrome"]
   ["com.brave.Browser" "Brave Browser"]
   ["com.microsoft.edgemac" "Microsoft Edge"]
   ["org.chromium.Chromium" "Chromium"]
   ["com.vivaldi.Vivaldi" "Vivaldi"]
   ["company.thebrowser.Browser" "Arc"]])

(def bundle-ids
  (into (array-map) bundle-id-entries))

(def apps
  (mapv second bundle-id-entries))

(def wake-modes ["window" "launch" "off"])
(def ^String default-wake-mode "window")
(def ^:const poll-seconds 0.5)
(def ^:const launch-seconds 15.0)
(def ^:const settle-seconds 15.0)
(def ^String stopped "stopped")

(defn windows-script ^String [app]
  (as/render-applescript "windows" {"APP" app}))

(defn parse-windows [out-text]
  (->> (str/split (or out-text "") #"\r?\n" -1)
       (remove #(= % ""))
       (mapv (fn [line]
               (let [fields (str/split line #"\t" -1)]
                 {:id (nth fields 0 "")
                  :given-name (nth fields 1 "")
                  :title (nth fields 2 "")
                  :urls (if (> (count fields) 3)
                          (subvec fields 3)
                          [])})))))

(defn list-lines [found urls?]
  (into []
        (mapcat (fn [{:keys [app windows]}]
                  (mapcat (fn [{:keys [id given-name title urls]}]
                            (let [hdr (str app "\t" id "\t" given-name "\t" title)]
                              (if urls?
                                (into [hdr] (map #(str "\t" %) urls))
                                [hdr])))
                          windows)))
        found))

(defn marker-lines [found ^String marker]
  (into []
        (mapcat (fn [{:keys [app windows]}]
                  (keep (fn [{:keys [id given-name title urls]}]
                          (when (some #(str/includes? ^String % marker) urls)
                            (str app "\t" id "\t" given-name "\t" title)))
                        windows)))
        found))

(defn app-query ^String [^String app-name]
  (str "kMDItemContentType == \"com.apple.application-bundle\" && kMDItemFSName == \""
       app-name ".app\""))

(defn- strip-app-suffix [^String v]
  (if (str/ends-with? (str/lower-case v) ".app")
    (subs v 0 (- (count v) 4))
    v))

(defn expand-tilde
  "Expands a leading `~` or `~/` using `home`; returns nil for `~otheruser`."
  [^String input ^String home]
  (cond
    (= input "~") home
    (str/starts-with? input "~/") (sp/join-path home (subs input 2))
    (str/starts-with? input "~") nil
    :else input))

(defn entry-keys [^String entry]
  (let [folded (str/lower-case entry)]
    #{folded (strip-app-suffix folded)}))

(def ^:private known-by-key
  (into {}
        (mapcat (fn [[bid bname]]
                  [[(str/lower-case bid) bid]
                   [(str/lower-case bname) bid]]))
        bundle-id-entries))

(defn entry-bundle-id [^String entry read-bundle-id ^String home]
  (if-let [known (some known-by-key (entry-keys entry))]
    known
    (when (or (str/includes? entry "/") (str/starts-with? entry "~"))
      (when-let [expanded (expand-tilde entry home)]
        (read-bundle-id expanded)))))

(defn- file-basename ^String [^String p]
  (let [fn-path (.getFileName (ufs/path-of p))]
    (if (nil? fn-path) p (str fn-path))))

(defn never-to-use [app entries read-bundle-id ^String home]
  (let [own (into #{}
                  (map str/lower-case)
                  [(:name app)
                   (:bundle-id app)
                   (:path app)
                   (strip-app-suffix (file-basename (:path app)))])]
    (loop [xs entries]
      (if (empty? xs)
        nil
        (let [entry (first xs)]
          (if (or (some own (entry-keys entry))
                  (= (:bundle-id app) (entry-bundle-id entry read-bundle-id home)))
            entry
            (recur (rest xs))))))))

(defn guarded-script ^String [target expression]
  (as/render-applescript "guarded"
                         {"TARGET" target
                          "EXPRESSION" expression
                          "STOPPED" stopped}))

(defn- run-osascript [script run-proc]
  (let [res (run-proc ["osascript" "-e" script])]
    (when (and (some? res) (zero? (long (:exit res))))
      (:stdout res))))

(defn resolve-app
  "Resolves an app `.app` path or Spotlight name to `{:ok true :app {:name :bundle-id :path}}`
  or `{:ok false :reason ...}`."
  [^String app io]
  (let [trimmed-name (if (str/ends-with? app ".app")
                       (subs app 0 (- (count app) 4))
                       app)
        path-res
        (cond
          (or (str/includes? app "/") (str/starts-with? app "~"))
          (if-let [expanded (expand-tilde app (:home io))]
            {:ok true :path expanded}
            {:ok false :reason (str "not an app path: " (json/write-json app))})

          (or (= trimmed-name "") (some? (re-find #"[\"\\*]" trimmed-name)))
          {:ok false :reason (str "not an app name: " (json/write-json app))}

          :else
          (let [res ((:run-process io) ["mdfind" (app-query trimmed-name)])]
            (if (or (nil? res) (not (zero? (long (:exit res)))))
              {:ok false
               :reason (str "Spotlight (mdfind) failed looking up " trimmed-name "; set its path instead")}
              (let [paths (->> (str/split (:stdout res) #"\r?\n" -1)
                               (remove #(= % ""))
                               distinct
                               vec)]
                (cond
                  (empty? paths)
                  {:ok false
                   :reason (str "no app named " trimmed-name ".app found by Spotlight; set its path instead")}

                  (> (count paths) 1)
                  {:ok false
                   :reason (str (count paths) " apps named " trimmed-name ".app: "
                                (str/join ", " paths) "; set the path of the one to use")}

                  :else
                  {:ok true :path (first paths)})))))]
    (if-not (:ok path-res)
      path-res
      (let [p (:path path-res)
            bid ((:read-bundle-id io) p)]
        (if (nil? bid)
          {:ok false :reason (str p " has no bundle id; is it an app?")}
          (if-let [browser (get bundle-ids bid)]
            {:ok true :app {:name browser :bundle-id bid :path p}}
            {:ok false
             :reason (str p " (" bid ") is none of the browsers this script reads: "
                          (str/join ", " apps))}))))))

(defn running-apps [run-proc]
  (loop [xs apps
         acc-apps []
         warnings []]
    (if (empty? xs)
      {:apps acc-apps
       :stderr (apply str warnings)}
      (let [app (first xs)
            running (run-osascript (str "application \"" app "\" is running") run-proc)]
        (if (not= "true" (str/trim (or running "")))
          (recur (rest xs) acc-apps warnings)
          (let [win-out (run-osascript (windows-script app) run-proc)]
            (if (nil? win-out)
              (recur (rest xs)
                     acc-apps
                     (conj warnings
                           (str "declarative-tab-groups which: " app
                                " is running but did not answer; skipped\n")))
              (recur (rest xs)
                     (conj acc-apps {:app app :windows (parse-windows win-out)})
                     warnings))))))))

(defn wake-app [app mode settle io]
  (let [target (str "application id \"" (:bundle-id app) "\"")
        run-proc (:run-process io)
        sleep-s (:sleep-seconds io)
        clock-s (:clock-seconds io)
        ask (fn [expr]
              (when-let [s (run-osascript (guarded-script target expr) run-proc)]
                (str/trim s)))
        has-window? (fn []
                      (let [cnt (ask "count windows")]
                        (and (some? cnt) (not= cnt stopped) (not= cnt "0"))))]
    (if (= mode "off")
      {:status (:failure out/exit-codes)
       :line (str "wake is off; " (:name app) " left as it is")}
      (let [running? (= "true" (str/trim (or (run-osascript (str target " is running") run-proc) "")))
            launched? (not running?)]
        (if (and launched? (not= mode "launch"))
          {:status (:failure out/exit-codes)
           :line (str (:name app) " is not running, and wake --mode window never launches it")}
          (let [launch-err
                (when launched?
                  (let [opened (run-proc ["open" "-g" (:path app)])]
                    (if (or (nil? opened) (not (zero? (long (:exit opened)))))
                      (str "could not launch " (:path app))
                      (let [deadline (+ (double (clock-s)) launch-seconds)]
                        (loop []
                          (when (and (not (has-window?))
                                     (< (double (clock-s)) deadline))
                            (sleep-s poll-seconds)
                            (recur)))
                        nil))))]
            (if (some? launch-err)
              {:status (:failure out/exit-codes)
               :line launch-err}
              (let [cnt (ask "count windows")]
                (cond
                  (= cnt stopped)
                  {:status (:failure out/exit-codes)
                   :line (if launched?
                           (str (:name app) " did not start within " (long launch-seconds) " s")
                           (str (:name app) " quit"))}

                  (or (nil? cnt) (nil? (re-matches #"\d+" cnt)))
                  {:status (:failure out/exit-codes)
                   :line (str (:name app) " did not answer; the terminal may lack Automation permission for it")}

                  :else
                  (let [opening? (= cnt "0")
                        win-id (ask (if opening? "id of (make new window)" "id of window 1"))]
                    (if (or (str/blank? win-id) (= win-id stopped))
                      {:status (:failure out/exit-codes)
                       :line (str (:name app) " did not give a window id")}
                      (let [action (cond launched? "launched"
                                         opening? "opened"
                                         :else "already-open")]
                        (when (not= action "already-open")
                          (sleep-s (double settle)))
                        {:status (:success out/exit-codes)
                         :line (str (:name app) "\t" win-id "\t" action)}))))))))))))

(defn run-which [action io]
  (if (not= "darwin" (:platform io))
    {:stdout ""
     :stderr "declarative-tab-groups which: macOS only (it uses AppleScript)\n"
     :status (:usage out/exit-codes)}
    (case (:mode action)
      :resolve
      (let [resolved (resolve-app (:app action) io)]
        (if-not (:ok resolved)
          {:stdout ""
           :stderr (str "declarative-tab-groups which: " (:reason resolved) "\n")
           :status (:failure out/exit-codes)}
          (let [a (:app resolved)]
            {:stdout (str (:name a) "\t" (:bundle-id a) "\t" (:path a) "\n")
             :stderr ""
             :status (:success out/exit-codes)})))

      :list
      (let [{:keys [apps stderr]} (running-apps (:run-process io))
            lines (list-lines apps (:urls action))]
        {:stdout (if (empty? lines) "" (str (str/join "\n" lines) "\n"))
         :stderr stderr
         :status (:success out/exit-codes)})

      :marker
      (let [{:keys [apps stderr]} (running-apps (:run-process io))
            hits (marker-lines apps (:marker action))]
        {:stdout (if (empty? hits) "" (str (str/join "\n" hits) "\n"))
         :stderr stderr
         :status (if (seq hits)
                   (:success out/exit-codes)
                   (:failure out/exit-codes))}))))

(defn run-wake [options io]
  (cond
    (not= "darwin" (:platform io))
    {:stdout ""
     :stderr "declarative-tab-groups wake: macOS only (it uses AppleScript)\n"
     :status (:usage out/exit-codes)}

    (= "off" (:mode options))
    {:stdout ""
     :stderr "declarative-tab-groups wake: wake is off; nothing done\n"
     :status (:failure out/exit-codes)}

    :else
    (let [resolved (resolve-app (:app options) io)]
      (if-not (:ok resolved)
        {:stdout ""
         :stderr (str "declarative-tab-groups wake: " (:reason resolved) "\n")
         :status (:failure out/exit-codes)}
        (let [app (:app resolved)
              refused (never-to-use app (:never-use options) (:read-bundle-id io) (:home io))]
          (if (some? refused)
            {:stdout ""
             :stderr (str "declarative-tab-groups wake: refusing to wake " (:name app)
                          ": it matches --never-use " refused "\n")
             :status (:usage out/exit-codes)}
            (let [warnings (->> (:never-use options)
                                (keep (fn [entry]
                                        (when (nil? (entry-bundle-id entry (:read-bundle-id io) (:home io)))
                                          (str "declarative-tab-groups wake: --never-use " entry
                                               " names no browser this script reads; ignored\n"))))
                                (apply str))
                  woken (wake-app app (:mode options) (:settle options) io)]
              (if (== (:status woken) (:success out/exit-codes))
                {:stdout (str (:line woken) "\n")
                 :stderr warnings
                 :status (:success out/exit-codes)}
                {:stdout ""
                 :stderr (str warnings "declarative-tab-groups wake: " (:line woken) "\n")
                 :status (:status woken)}))))))))
