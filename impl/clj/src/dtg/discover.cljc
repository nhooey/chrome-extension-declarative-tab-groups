(ns dtg.discover
  "Pure progressive disambiguation over discovered live native-messaging host sockets."
  (:require [clojure.string :as str]))

(def browser-display
  {"chrome" "Google Chrome"
   "brave" "Brave"})

(defn- host-sort-key [host]
  [(get host "browser")
   (get host "pid")
   (get host "path")])

(defn- matches-selector? [host selector]
  (and (or (not (contains? selector "browser"))
           (nil? (get selector "browser"))
           (= (get host "browser") (get selector "browser")))
       (or (not (contains? selector "pid"))
           (nil? (get selector "pid"))
           (= (get host "pid") (get selector "pid")))))

(defn- describe-option [host browser-count]
  (let [browser (get host "browser")
        label (get browser-display browser browser)
        pid (get host "pid")]
    (if (= 1 browser-count)
      (str "--browser " browser " (" label ", pid " pid ")")
      (str "--pid " pid " (" label ", " (get host "path") ")"))))

(defn- describe-filter [selector]
  (let [b (get selector "browser")
        p (get selector "pid")
        parts (cond-> []
                (some? b) (conj (get browser-display b b))
                (some? p) (conj (str "pid " p)))]
    (str/join " " parts)))

(defn resolve-target
  "Pure progressive disambiguation over discovered live hosts:
  - 1 match: selected automatically.
  - 0 matches: none, noting any running alternatives when filtered.
  - 2+ matches: ambiguous, listing the minimal CLI flag for each match."
  [hosts selector]
  (let [sel (or selector {})
        sorted (vec (sort-by host-sort-key hosts))
        matches (filterv #(matches-selector? % sel) sorted)]
    (cond
      (= 1 (count matches))
      {"kind" "selected"
       "host" (first matches)}

      (empty? matches)
      (let [flt (describe-filter sel)]
        (cond
          (= flt "")
          {"kind" "none"
           "message" "no running browser host answered"}

          (empty? sorted)
          {"kind" "none"
           "message" (str "no " flt " host answered")}

          :else
          (let [avail (str/join ", "
                                (map (fn [h]
                                       (let [b (get h "browser")]
                                         (str (get browser-display b b) " (pid " (get h "pid") ")")))
                                     sorted))]
            {"kind" "none"
             "message" (str "no " flt " host answered; running: " avail)})))

      :else
      (let [counts (frequencies (map #(get % "browser") matches))
            distinct-browsers (vec (distinct (map #(get % "browser") matches)))
            heading (if (= 1 (count distinct-browsers))
                      (let [b (first distinct-browsers)]
                        (str (count matches) " " (get browser-display b b) " instances are connected"))
                      (str (count matches) " browser instances are connected"))
            choices (str/join ", "
                              (map (fn [h]
                                     (describe-option h (get counts (get h "browser") 1)))
                                   matches))]
        {"kind" "ambiguous"
         "matches" matches
         "message" (str heading "; choose one with: " choices)}))))
