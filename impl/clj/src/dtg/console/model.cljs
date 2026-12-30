(ns dtg.console.model
  "Pure filtering, search, and human-friendly timestamp/duration formatting for
  the Replicant command console using native `Intl.RelativeTimeFormat` and
  `pretty-ms`. Zero DOM or Chrome API dependencies."
  (:require ["pretty-ms" :as pretty-ms-mod]
            [clojure.string :as str]
            [dtg.json :as json]
            [goog.object :as gobj]))

(def ^:private pretty-ms-fn
  (if (fn? pretty-ms-mod)
    pretty-ms-mod
    (gobj/get pretty-ms-mod "default")))

(def feed-filters
  ["mutations" "problems" "all" "queries"])

(def feed-filter-labels
  {"mutations" "Mutations"
   "problems" "Failures & Skips"
   "all" "All"
   "queries" "Queries"})

(def ^:private ^js relative-time
  (let [rtf-ctor (gobj/get js/Intl "RelativeTimeFormat")]
    (new rtf-ctor "en" (js-obj "numeric" "auto" "style" "short"))))

(def ^:private relative-units
  [["day" 86400]
   ["hour" 3600]
   ["minute" 60]
   ["second" 1]])

(defn matches-filter
  "Whether `entry` belongs in the selected feed filter tab."
  [entry filter-key]
  (case filter-key
    "all" true
    "mutations" (= "apply" (get-in entry ["request" "command"]))
    "queries" (= "query" (get-in entry ["request" "command"]))
    "problems" (let [status (get-in entry ["summary" "status"])
                     skipped (or (get-in entry ["summary" "counts" "skipped"]) 0)
                     failed (or (get-in entry ["summary" "counts" "failed"]) 0)]
                 (or (= status "aborted")
                     (= status "error")
                     (pos? skipped)
                     (pos? failed)))
    true))

(defn- searchable-text [entry]
  (let [req (get entry "request")
        meta-map (get req "meta")
        summary (get entry "summary")
        tab-bits (mapcat (fn [t]
                           (concat [(or (get t "title") "")
                                    (or (get t "url") "")
                                    (or (get t "groupTitle") "")
                                    (or (get t "action") "")
                                    (or (get t "reason") "")]
                                   (or (get t "transitions") [])))
                         (or (get summary "affectedTabs") []))]
    (-> (concat [(or (get req "command") "")
                 (or (get entry "source") "")
                 (or (get summary "headline") "")
                 (or (get summary "status") "")
                 (or (get meta-map "caller") "")
                 (or (get meta-map "reason") "")]
                tab-bits
                [(json/write-json req)])
        (->> (str/join " "))
        str/lower-case)))

(defn matches-search
  "Case-insensitive substring search across summary, provenance, tabs, and request JSON."
  [entry raw-query]
  (let [needle (str/lower-case (str/trim (or raw-query "")))]
    (or (= "" needle)
        (str/includes? (searchable-text entry) needle))))

(defn filter-entries
  "Filters history entries by active filter tab and search query."
  [entries filter-key search]
  (filterv (fn [entry]
             (and (matches-filter entry filter-key)
                  (matches-search entry search)))
           entries))

(defn count-by-filter
  "Counts matching entries for each filter tab badge."
  [entries]
  {"mutations" (count (filter #(matches-filter % "mutations") entries))
   "problems" (count (filter #(matches-filter % "problems") entries))
   "all" (count entries)
   "queries" (count (filter #(matches-filter % "queries") entries))})

(defn format-relative-age
  "Formats a human-friendly relative timestamp via native `Intl.RelativeTimeFormat`."
  [timestamp-ms now-ms]
  (let [diff-sec (max 0 (js/Math.floor (/ (- now-ms timestamp-ms) 1000)))]
    (if (< diff-sec 5)
      (.format relative-time 0 "second")
      (let [[unit secs] (or (first (filter (fn [[_ s]] (>= diff-sec s)) relative-units))
                            ["second" 1])]
        (.format relative-time (- (js/Math.floor (/ diff-sec secs))) unit)))))

(defn format-idle-age
  "Formats a human-friendly idle age badge for a tab's `lastAccessed` timestamp."
  [last-accessed-ms now-ms]
  (when (and (number? last-accessed-ms) (js/Number.isFinite last-accessed-ms))
    (let [age-ms (max 0 (- now-ms last-accessed-ms))]
      (if (< age-ms 60000)
        "idle <1m"
        (str "idle " (pretty-ms-fn age-ms (js-obj "compact" true)))))))

(defn format-duration
  "Formats a request execution duration in milliseconds via `pretty-ms`."
  [duration-ms]
  (pretty-ms-fn (max 0 (js/Math.round duration-ms))))
