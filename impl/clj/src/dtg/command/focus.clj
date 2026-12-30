(ns dtg.command.focus
  "`focus` subcommand: bring the first running Chromium-family browser tab
  whose URL starts with `<url-prefix>` to the front via AppleScript (macOS only)."
  (:require [clojure.string :as str]
            [dtg.command.applescript :as as]
            [dtg.command.output :as out]))

(set! *warn-on-reflection* true)

(def default-focus-apps
  ["Google Chrome"
   "Brave Browser"
   "Chromium"
   "Microsoft Edge"
   "Vivaldi"
   "Google Chrome Beta"
   "Google Chrome Canary"])

(defn focus-script ^String [^String app-name]
  (as/render-applescript "focus" {"APP" (str/replace app-name "\"" "")}))

(defn run-focus [options io]
  (if (not= "darwin" (:platform io))
    {:stdout ""
     :stderr "declarative-tab-groups focus: macOS only\n"
     :status (:usage out/exit-codes)}
    (let [apps (if (seq (:apps options))
                 (vec (:apps options))
                 default-focus-apps)
          prefix (:prefix options)
          run-proc (:run-process io)]
      (loop [xs apps]
        (if (empty? xs)
          {:stdout ""
           :stderr (str "no tab starts with " prefix
                        " in a running one of: " (str/join " " apps) "\n")
           :status (:failure out/exit-codes)}
          (let [app-name (first xs)
                running (run-proc ["pgrep" "-qf" (str "/" app-name ".app/Contents/MacOS/" app-name)])]
            (if (or (nil? running) (not (zero? (long (:exit running)))))
              (recur (rest xs))
              (let [res (run-proc ["osascript" "-e" (focus-script app-name) prefix])]
                (if (and (some? res)
                         (zero? (long (:exit res)))
                         (= "yes" (str/trim (:stdout res))))
                  {:stdout (str "focused in " app-name "\n")
                   :stderr ""
                   :status (:success out/exit-codes)}
                  (recur (rest xs)))))))))))
