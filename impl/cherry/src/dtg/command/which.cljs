(ns dtg.command.which
  "`which` and `wake`: inspect running Chromium-family browser windows via
  AppleScript, resolve app names/paths to bundle IDs, and wake without focus."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require ["node:path" :as path]
            [clojure.string :as str]
            [dtg.command.applescript-templates :as tpl]
            [dtg.command.output :as out]
            [dtg.json :as json]))

(def bundle-ids
  (array-map
   "com.google.Chrome" "Google Chrome"
   "com.brave.Browser" "Brave Browser"
   "com.microsoft.edgemac" "Microsoft Edge"
   "org.chromium.Chromium" "Chromium"
   "com.vivaldi.Vivaldi" "Vivaldi"
   "company.thebrowser.Browser" "Arc"))

(def apps (vec (vals bundle-ids)))
(def wake-modes ["window" "launch" "off"])
(def default-wake-mode "window")
(def poll-seconds 0.5)
(def launch-seconds 15)
(def settle-seconds 15)
(def stopped "stopped")

(defn windows-script [app]
  (tpl/render-applescript "windows" {"APP" app}))

(defn parse-windows [out-text]
  (->> (str/split out-text #"\r?\n")
       (remove #(= % ""))
       (mapv (fn [line]
               (let [fields (vec (str/split line #"\t" -1))]
                 {:id (get fields 0 "")
                  :given-name (get fields 1 "")
                  :title (get fields 2 "")
                  :urls (if (> (count fields) 3) (subvec fields 3) [])})))))

(defn list-lines [found urls?]
  (into []
        (mapcat
         (fn [{:keys [app windows]}]
           (mapcat
            (fn [win]
              (into [(str app "\t" (:id win) "\t" (:given-name win) "\t" (:title win))]
                    (when urls?
                      (map #(str "\t" %) (:urls win)))))
            windows)))
        found))

(defn marker-lines [found marker]
  (into []
        (mapcat
         (fn [{:keys [app windows]}]
           (->> windows
                (filter (fn [win]
                          (some #(str/includes? % marker) (:urls win))))
                (map (fn [win]
                       (str app "\t" (:id win) "\t" (:given-name win) "\t" (:title win)))))))
        found))

(defn app-query [app-name]
  (str "kMDItemContentType == \"com.apple.application-bundle\" && kMDItemFSName == \"" app-name ".app\""))

(defn- strip-app-suffix [value]
  (if (str/ends-with? (str/lower-case value) ".app")
    (subs value 0 (- (count value) 4))
    value))

(defn expand-tilde [input home]
  (cond
    (= input "~") home
    (str/starts-with? input "~/") (path/join home (subs input 2))
    (str/starts-with? input "~") nil
    :else input))

(defn entry-keys [entry]
  (let [folded (str/lower-case entry)]
    #{folded (strip-app-suffix folded)}))

(def ^:private known-by-key
  (into {}
        (mapcat (fn [[bid bname]]
                  [[(str/lower-case bid) bid]
                   [(str/lower-case bname) bid]]))
        bundle-ids))

(defn ^:async entry-bundle-id [entry read-bundle-id home]
  (let [ks (vec (entry-keys entry))
        known (some known-by-key ks)]
    (if (some? known)
      known
      (if (and (not (str/includes? entry "/"))
               (not (str/starts-with? entry "~")))
        nil
        (when-let [expanded (expand-tilde entry home)]
          (js-await (read-bundle-id expanded)))))))

(defn ^:async never-to-use [app entries read-bundle-id home]
  (let [own (into #{}
                  (map str/lower-case)
                  [(:name app)
                   (:bundle-id app)
                   (:path app)
                   (strip-app-suffix (path/basename (:path app)))])]
    (loop [idx 0]
      (if (>= idx (count entries))
        nil
        (let [entry (nth entries idx)
              ks (entry-keys entry)]
          (if (some #(contains? own %) ks)
            entry
            (if (= (:bundle-id app) (js-await (entry-bundle-id entry read-bundle-id home)))
              entry
              (recur (inc idx)))))))))

(defn guarded-script [target expression]
  (tpl/render-applescript "guarded"
                          {"TARGET" target
                           "EXPRESSION" expression
                           "STOPPED" stopped}))

(defn- ^:async run-osascript [script run-proc]
  (let [res (js-await (run-proc ["osascript" "-e" script]))]
    (when (and (some? res) (= 0 (get res "exit")))
      (get res "stdout"))))

(defn ^:async resolve-app [app io]
  (let [app-name (if (str/ends-with? app ".app")
                   (subs app 0 (- (count app) 4))
                   app)
        path-res
        (cond
          (or (str/includes? app "/") (str/starts-with? app "~"))
          (if-let [expanded (expand-tilde app (:home io))]
            {:ok true :path expanded}
            {:ok false :reason (str "not an app path: " (json/write-json app))})

          (or (= app-name "") (some? (re-find #"[\"\\*]" app-name)))
          {:ok false :reason (str "not an app name: " (json/write-json app))}

          :else
          (let [res (js-await ((:run-process io) ["mdfind" (app-query app-name)]))]
            (if (or (nil? res) (not= 0 (get res "exit")))
              {:ok false
               :reason (str "Spotlight (mdfind) failed looking up " app-name "; set its path instead")}
              (let [paths (->> (str/split (get res "stdout") #"\r?\n")
                               (remove #(= % ""))
                               distinct
                               vec)]
                (cond
                  (empty? paths)
                  {:ok false
                   :reason (str "no app named " app-name ".app found by Spotlight; set its path instead")}

                  (> (count paths) 1)
                  {:ok false
                   :reason (str (count paths) " apps named " app-name ".app: "
                                (str/join ", " paths)
                                "; set the path of the one to use")}

                  :else
                  {:ok true :path (first paths)})))))]
    (if-not (:ok path-res)
      path-res
      (let [app-path (:path path-res)
            bid (js-await ((:read-bundle-id io) app-path))]
        (if (nil? bid)
          {:ok false :reason (str app-path " has no bundle id; is it an app?")}
          (if-let [browser (get bundle-ids bid)]
            {:ok true :app {:name browser :bundle-id bid :path app-path}}
            {:ok false
             :reason (str app-path " (" bid ") is none of the browsers this script reads: "
                          (str/join ", " apps))}))))))

(defn ^:async running-apps [run-proc]
  (loop [idx 0
         found []
         warnings []]
    (if (>= idx (count apps))
      {:apps found :stderr (apply str warnings)}
      (let [app (nth apps idx)
            running (js-await (run-osascript (str "application \"" app "\" is running") run-proc))]
        (if (not= "true" (str/trim (or running "")))
          (recur (inc idx) found warnings)
          (let [out-text (js-await (run-osascript (windows-script app) run-proc))]
            (if (nil? out-text)
              (recur (inc idx)
                     found
                     (conj warnings
                           (str "declarative-tab-groups which: " app " is running but did not answer; skipped\n")))
              (recur (inc idx)
                     (conj found {:app app :windows (parse-windows out-text)})
                     warnings))))))))

(defn- ^:async ask-guarded [target run-proc expr]
  (when-let [o (js-await (run-osascript (guarded-script target expr) run-proc))]
    (str/trim o)))

(defn- ^:async target-has-window? [ask]
  (let [c (js-await (ask "count windows"))]
    (and (some? c) (not= c stopped) (not= c "0"))))

(defn ^:async wake-app [app mode settle io]
  (let [target (str "application id \"" (:bundle-id app) "\"")
        run-proc (:run-process io)
        ask #(ask-guarded target run-proc %)
        has-window? #(target-has-window? ask)]
    (if (= mode "off")
      {:status (:failure out/exit-codes)
       :line (str "wake is off; " (:name app) " left as it is")}
      (let [running? (= "true" (str/trim (or (js-await (run-osascript (str target " is running") run-proc)) "")))
            launched? (not running?)
            launch-err
            (when launched?
              (if (not= mode "launch")
                {:status (:failure out/exit-codes)
                 :line (str (:name app) " is not running, and wake --mode window never launches it")}
                (let [opened (js-await (run-proc ["open" "-g" (:path app)]))]
                  (if (or (nil? opened) (not= 0 (get opened "exit")))
                    {:status (:failure out/exit-codes)
                     :line (str "could not launch " (:path app))}
                    (let [deadline (+ ((:clock-seconds io)) launch-seconds)]
                      (loop []
                        (when (and (not (js-await (has-window?)))
                                   (< ((:clock-seconds io)) deadline))
                          (js-await ((:sleep-seconds io) poll-seconds))
                          (recur)))
                      nil)))))]
        (if (some? launch-err)
          launch-err
          (let [cnt (js-await (ask "count windows"))]
            (cond
              (= cnt stopped)
              {:status (:failure out/exit-codes)
               :line (if launched?
                       (str (:name app) " did not start within " launch-seconds " s")
                       (str (:name app) " quit"))}

              (or (nil? cnt) (nil? (re-matches #"\d+" cnt)))
              {:status (:failure out/exit-codes)
               :line (str (:name app) " did not answer; the terminal may lack Automation permission for it")}

              :else
              (let [opening? (= cnt "0")
                    win-id (js-await (ask (if opening? "id of (make new window)" "id of window 1")))]
                (if (or (nil? win-id) (= win-id "") (= win-id stopped))
                  {:status (:failure out/exit-codes)
                   :line (str (:name app) " did not give a window id")}
                  (let [action (cond launched? "launched" opening? "opened" :else "already-open")]
                    (when (not= action "already-open")
                      (js-await ((:sleep-seconds io) settle)))
                    {:status (:success out/exit-codes)
                     :line (str (:name app) "\t" win-id "\t" action)}))))))))))

(defn ^:async run-which [action io]
  (if (not= "darwin" (:platform io))
    {:stdout ""
     :stderr "declarative-tab-groups which: macOS only (it uses AppleScript)\n"
     :status (:usage out/exit-codes)}
    (case (:mode action)
      "resolve"
      (let [resolved (js-await (resolve-app (:app action) io))]
        (if-not (:ok resolved)
          {:stdout ""
           :stderr (str "declarative-tab-groups which: " (:reason resolved) "\n")
           :status (:failure out/exit-codes)}
          (let [a (:app resolved)]
            {:stdout (str (:name a) "\t" (:bundle-id a) "\t" (:path a) "\n")
             :stderr ""
             :status (:success out/exit-codes)})))

      "list"
      (let [{:keys [apps stderr]} (js-await (running-apps (:run-process io)))
            lines (list-lines apps (true? (:urls action)))]
        {:stdout (if (empty? lines) "" (str (str/join "\n" lines) "\n"))
         :stderr stderr
         :status (:success out/exit-codes)})

      "marker"
      (let [{:keys [apps stderr]} (js-await (running-apps (:run-process io)))
            hits (marker-lines apps (:marker action))]
        {:stdout (if (empty? hits) "" (str (str/join "\n" hits) "\n"))
         :stderr stderr
         :status (if (seq hits) (:success out/exit-codes) (:failure out/exit-codes))}))))

(defn ^:async run-wake [options io]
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
    (let [resolved (js-await (resolve-app (:app options) io))]
      (if-not (:ok resolved)
        {:stdout ""
         :stderr (str "declarative-tab-groups wake: " (:reason resolved) "\n")
         :status (:failure out/exit-codes)}
        (let [app (:app resolved)
              never-entries (vec (:never-use options))
              refused (js-await (never-to-use app never-entries (:read-bundle-id io) (:home io)))]
          (if (some? refused)
            {:stdout ""
             :stderr (str "declarative-tab-groups wake: refusing to wake " (:name app)
                          ": it matches --never-use " refused "\n")
             :status (:usage out/exit-codes)}
            (let [warnings (loop [idx 0
                                  acc []]
                             (if (>= idx (count never-entries))
                               acc
                               (let [entry (nth never-entries idx)
                                     bid (js-await (entry-bundle-id entry (:read-bundle-id io) (:home io)))]
                                 (recur (inc idx)
                                        (if (nil? bid)
                                          (conj acc (str "declarative-tab-groups wake: --never-use "
                                                         entry " names no browser this script reads; ignored\n"))
                                          acc)))))
                  woken (js-await (wake-app app (:mode options) (:settle options) io))]
              (if (= (:success out/exit-codes) (:status woken))
                {:stdout (str (:line woken) "\n")
                 :stderr (apply str warnings)
                 :status (:success out/exit-codes)}
                {:stdout ""
                 :stderr (str (apply str warnings) "declarative-tab-groups wake: " (:line woken) "\n")
                 :status (:status woken)}))))))))
