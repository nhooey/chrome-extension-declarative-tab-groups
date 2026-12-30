(ns dtg.command.focus
  "`focus`: bring the first running Chromium-family browser tab matching a URL
  prefix to the front via AppleScript (macOS only)."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require [clojure.string :as str]
            [dtg.command.applescript-templates :as tpl]
            [dtg.command.output :as out]))

(def default-focus-apps
  ["Google Chrome"
   "Brave Browser"
   "Chromium"
   "Microsoft Edge"
   "Vivaldi"
   "Google Chrome Beta"
   "Google Chrome Canary"])

(defn focus-script [app-name]
  (tpl/render-applescript "focus" {"APP" (str/replace app-name "\"" "")}))

(defn ^:async run-focus [options io]
  (if (not= "darwin" (:platform io))
    {:stdout ""
     :stderr "declarative-tab-groups focus: macOS only\n"
     :status (:usage out/exit-codes)}
    (let [candidate-apps (if (seq (:apps options))
                           (vec (:apps options))
                           default-focus-apps)
          prefix (:prefix options)
          run-proc (:run-process io)]
      (loop [idx 0]
        (if (>= idx (count candidate-apps))
          {:stdout ""
           :stderr (str "no tab starts with " prefix " in a running one of: "
                        (str/join " " candidate-apps) "\n")
           :status (:failure out/exit-codes)}
          (let [app-name (nth candidate-apps idx)
                running (js-await (run-proc ["pgrep" "-qf" (str "/" app-name ".app/Contents/MacOS/" app-name)]))]
            (if (or (nil? running) (not= 0 (get running "exit")))
              (recur (inc idx))
              (let [res (js-await (run-proc ["osascript" "-e" (focus-script app-name) prefix]))]
                (if (and (some? res)
                         (= 0 (get res "exit"))
                         (= "yes" (str/trim (get res "stdout"))))
                  {:stdout (str "focused in " app-name "\n")
                   :stderr ""
                   :status (:success out/exit-codes)}
                  (recur (inc idx)))))))))))
