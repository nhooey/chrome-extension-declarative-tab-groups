(ns dtg.command.applescript-templates
  "Standalone AppleScript template renderer backed by spec/applescript/*.applescript."
  (:require ["./applescript_templates_raw.mjs" :refer [APPLESCRIPT_FILES APPLESCRIPT_TEMPLATES]]
            [clojure.string :as str]))

(def applescript-files (js->clj APPLESCRIPT_FILES))
(def applescript-templates (js->clj APPLESCRIPT_TEMPLATES))

(defn render-applescript
  "Replaces `__KEY__` placeholders in a named AppleScript template."
  [template-name values]
  (reduce-kv
   (fn [script k v]
     (str/replace script (str "__" k "__") (str v)))
   (get applescript-templates template-name)
   values))
