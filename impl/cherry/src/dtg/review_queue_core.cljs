(ns dtg.review-queue-core
  "Pure logic of `review-queue`: item validation, ordering, stack detection,
  topic chunking, tab-group reconciliation decisions, notifications, and
  response/report formatting. No I/O."
  (:require [clojure.string :as str]
            [dtg.json :as json]
            [dtg.protocol :as proto]))

(def ^:private default-kind-priority 3)
(def program-name "declarative-tab-groups")

(def queue-kind-priority
  {"decision" 0
   "draft" default-kind-priority
   "merge" 2
   "report" 1
   "review" default-kind-priority})

(def queue-kinds
  ["decision" "draft" "merge" "report" "review"])

(def chunk-modes ["current-only" "all-open"])
(def queue-formats ["edn" "json"])

(def ^:private kind-set (set queue-kinds))
(def ^:private finished-states #{"MERGED" "CLOSED"})
(def ^:private github-sections
  {"pull" "pr"
   "issues" "issue"})

(def install-hint
  (str "Install the package from https://github.com/nhooey/chrome-extension-declarative-tab-groups, "
       "run `declarative-tab-groups install`, then load the unpacked extension in Google Chrome "
       "from the path it prints."))

(defn- stringify-key [k]
  (cond
    (string? k) k
    (keyword? k) (if-let [ns-part (namespace k)]
                   (str ns-part "/" (name k))
                   (name k))
    :else (str k)))

(defn normalize
  "Normalizes parsed queue items to string-keyed maps, stripping any leading `:` from `kind`."
  [items]
  (mapv (fn [item]
          (if-not (map? item)
            {}
            (let [m (into {}
                          (map (fn [[k v]] [(stringify-key k) v]))
                          item)
                  raw-kind (get m "kind")]
              (cond
                (keyword? raw-kind)
                (assoc m "kind" (name raw-kind))

                (and (string? raw-kind) (str/starts-with? raw-kind ":"))
                (assoc m "kind" (subs raw-kind 1))

                :else m))))
        items))

(defn web-url?
  "Whether `url` is an http or https URL with a host and no space, control character, or backslash."
  [url]
  (if-not (string? url)
    false
    (if-let [parsed (proto/parse-whatwg-url url)]
      (and (contains? #{"http:" "https:"} (:protocol parsed))
           (not= "" (:hostname parsed)))
      false)))

(defn problems
  "Validation problems for each item, 1-indexed."
  [items]
  (let [kind-list (str/join ", " queue-kinds)]
    (into []
          (mapcat
           (fn [[idx item]]
             (let [n (inc idx)
                   k (get item "kind")
                   u (get item "url")
                   t (get item "topic")]
               (cond-> []
                 (or (not (string? k)) (not (contains? kind-set k)))
                 (conj (str "item " n ": :kind must be one of " kind-list))

                 (not (string? u))
                 (conj (str "item " n ": :url is missing"))

                 (and (string? u) (not (web-url? u)))
                 (conj (str "item " n ": :url must be an http or https URL with no space"))

                 (not (string? t))
                 (conj (str "item " n ": :topic is missing"))))))
          (map-indexed vector items))))

(defn priority
  "Numeric priority of an item (lower first)."
  [item]
  (let [p (get item "priority")
        k (get item "kind")]
    (cond
      (number? p) p
      (contains? queue-kind-priority k) (get queue-kind-priority k)
      :else default-kind-priority)))

(defn finished?
  "Whether an item is finished (`done: true` or GitHub state MERGED/CLOSED)."
  [item]
  (or (true? (get item "done"))
      (let [st (get item "state")]
        (and (string? st) (contains? finished-states st)))))

(defn- stack-key [item]
  (let [sid (get item "stack-id")
        st (get item "stack")]
    (cond
      (and (string? sid) (not= sid "")) (str "id:" sid)
      (number? st) (str "topic:" (get item "topic"))
      :else nil)))

(defn- tier-key [item]
  (str (if (get item "deferred") "1" "0") ":" (priority item)))

(defn- topic-ranks [items]
  (reduce
   (fn [acc item]
     (let [t (get item "topic")]
       (if (contains? acc t)
         acc
         (assoc acc t (count acc)))))
   {}
   items))

(defn ordered
  "Orders items: deferred last, then priority, multi-item topics before singles,
  first-appearance topic rank, stack anchor, stack position, and original index."
  [items]
  (let [first-rank (topic-ranks items)
        indexed (vec (map-indexed (fn [idx item]
                                    {:item item :index idx :anchor idx})
                                  items))
        stack-tuple (fn [{:keys [item index]}]
                      [(if (get item "deferred") 1 0)
                       (priority item)
                       (get first-rank (get item "topic") 0)
                       index])
        first-member (reduce
                      (fn [acc entry]
                        (if-let [sk (stack-key (:item entry))]
                          (let [existing (get acc sk)]
                            (if (or (nil? existing)
                                    (neg? (compare (stack-tuple entry)
                                                   (stack-tuple existing))))
                              (assoc acc sk entry)
                              acc))
                          acc))
                      {}
                      indexed)
        joined (mapv
                (fn [entry]
                  (let [sk (stack-key (:item entry))
                        anchor (when sk (get first-member sk))]
                    (if (nil? anchor)
                      entry
                      (let [aitem (:item anchor)
                            base (-> (:item entry)
                                     (assoc "topic" (get aitem "topic")
                                            "priority" (priority aitem)))
                            updated (if (get aitem "deferred")
                                      (assoc base "deferred" true)
                                      (dissoc base "deferred"))]
                        {:item updated
                         :index (:index entry)
                         :anchor (:index anchor)}))))
                indexed)
        ranks (topic-ranks (map :item joined))
        topic-size (frequencies
                    (map (fn [{:keys [item]}]
                           (str (tier-key item) "\u0000" (get item "topic")))
                         joined))
        sort-tuple (fn [{:keys [item index anchor]}]
                     (let [skey (str (tier-key item) "\u0000" (get item "topic"))
                           st (get item "stack")]
                       [(if (get item "deferred") 1 0)
                        (priority item)
                        (if (= 1 (get topic-size skey)) 1 0)
                        (get ranks (get item "topic") 0)
                        anchor
                        (if (number? st) st 0)
                        index]))]
    (->> joined
         (sort-by sort-tuple)
         (mapv :item))))

(defn- stack-units [items]
  (reduce
   (fn [units item]
     (let [sk (stack-key item)
           last-unit (peek units)
           last-first (first last-unit)]
       (if (and (some? sk)
                (some? last-first)
                (= sk (stack-key last-first)))
         (conj (pop units) (conj last-unit item))
         (conj units [item]))))
   []
   items))

(defn- ceil-div [a b]
  (quot (+ a (dec b)) b))

(defn- split-evenly [size items]
  (loop [remaining (stack-units items)
         left (count items)
         pieces (ceil-div (count items) size)
         acc []]
    (if (empty? remaining)
      acc
      (let [denom (max pieces 1)
            target (ceil-div left denom)
            [taken used] (loop [idx 0
                                tk []]
                           (if (>= idx (count remaining))
                             [tk idx]
                             (let [unit (nth remaining idx)]
                               (if (and (seq tk)
                                        (> (+ (count tk) (count unit)) target))
                                 [tk idx]
                                 (recur (inc idx) (into tk unit))))))]
        (recur (subvec remaining used)
               (- left (count taken))
               (dec pieces)
               (conj acc taken))))))

(defn- partition-by-tier-and-topic [items]
  (loop [xs items
         prev-key nil
         groups []]
    (if (empty? xs)
      groups
      (let [item (first xs)
            k (str (tier-key item) "\u0000" (get item "topic"))]
        (if (and (= k prev-key) (seq groups))
          (recur (rest xs) k (conj (pop groups) (conj (peek groups) item)))
          (recur (rest xs) k (conj groups [item])))))))

(defn- gather-singles [groups]
  (let [[res pending]
        (reduce
         (fn [[acc pend] grp]
           (if (= 1 (count grp))
             [acc (into pend grp)]
             [(cond-> acc
                (seq pend) (conj pend)
                true (conj grp))
              []]))
         [[] []]
         groups)]
    (if (seq pending)
      (conj res pending)
      res)))

(defn- chunk-topic [items]
  (let [topics (vec (distinct (map #(get % "topic") items)))]
    (if (= 1 (count topics))
      (or (first topics) "mixed")
      "mixed")))

(defn plan
  "Chunks unfinished items in order, returning `{\"chunks\" [...], \"finished\" [...]}`."
  [size items]
  (let [finished (filterv finished? items)
        remaining (remove finished? items)
        grouped (gather-singles (partition-by-tier-and-topic (ordered (vec remaining))))
        pieces (into [] (mapcat #(split-evenly size %)) grouped)
        chunks (vec
                (map-indexed
                 (fn [idx xs]
                   {"chunk" (inc idx)
                    "topic" (chunk-topic xs)
                    "items" xs})
                 pieces))]
    {"chunks" chunks
     "finished" finished}))

(defn github-ref
  "Returns `{\"type\" \"pr\"|\"issue\", \"url\" canonical}` for a GitHub PR or issue URL, or nil."
  [url]
  (when-let [parsed (proto/parse-whatwg-url url)]
    (when (= "github.com" (:hostname parsed))
      (let [parts (str/split (:pathname parsed) #"/" -1)
            owner (get parts 1)
            repo (get parts 2)
            section (get parts 3)
            number (get parts 4)
            ref-type (get github-sections section)]
        (when (and (not (str/blank? owner))
                   (not (str/blank? repo))
                   (some? ref-type)
                   (some? number)
                   (some? (re-matches #"\d+" number)))
          {"type" ref-type
           "url" (str "https://github.com/" owner "/" repo "/" section "/" number)})))))

(defn page
  "Canonical identity of a URL: GitHub PR/issue URL, else URL without query, fragment, or trailing slash."
  [url]
  (if-let [ref (github-ref url)]
    (get ref "url")
    (if-let [parsed (proto/parse-whatwg-url url)]
      (let [p (:pathname parsed)
            trimmed (if (str/ends-with? p "/")
                      (subs p 0 (dec (count p)))
                      p)]
        (str (:protocol parsed) "//" (:hostname parsed) trimmed))
      url)))

(defn- repo-of [url]
  (let [ref-url (or (get (github-ref url) "url") "")
        idx (str/last-index-of ref-url "/pull/")]
    (if (nil? idx) "" (subs ref-url 0 idx))))

(defn pr-repos
  "Distinct repositories of the queue's pull requests as `github.com/owner/name`."
  [items]
  (into []
        (comp (keep (fn [item]
                      (let [ref (github-ref (get item "url"))]
                        (when (= "pr" (get ref "type"))
                          (let [r (repo-of (get item "url"))]
                            (when (str/starts-with? r "https://")
                              (subs r (count "https://"))))))))
              (distinct))
        items))

(defn stack-info
  "Detects stacks of 2+ open PRs where one PR's base equals another's head in the same repo."
  [open-prs]
  (let [by-repo (reduce
                 (fn [acc pr]
                   (let [r (repo-of (get pr "url"))]
                     (update acc r (fnil conj []) pr)))
                 {}
                 open-prs)]
    (reduce
     (fn [res [_ prs]]
       (let [by-head (into {} (map (fn [pr] [(get pr "head") pr])) prs)
             max-len (count prs)
             placed (mapv
                     (fn [pr]
                       (let [chain (loop [curr pr
                                          acc []]
                                     (if (or (nil? curr) (> (count acc) max-len))
                                       acc
                                       (let [next-acc (conj acc curr)
                                             parent (get by-head (get curr "base"))]
                                         (if (and (some? parent) (not= parent curr))
                                           (recur parent next-acc)
                                           next-acc))))
                             bottom (or (peek chain) pr)
                             pos {"stack-id" (get bottom "url")
                                  "stack" (count chain)}]
                         [(get pr "url") pos]))
                     prs)
             sizes (frequencies (map #(get (second %) "stack-id") placed))]
         (reduce
          (fn [m [u pos]]
            (if (> (get sizes (get pos "stack-id") 0) 1)
              (assoc m u pos)
              m))
          res
          placed)))
     {}
     by-repo)))

(defn with-stacks
  "Adds stack positions from `open-prs` and pulls in open stack members missing from `items`."
  [items open-prs]
  (let [info (stack-info open-prs)
        placed (mapv (fn [item]
                       (if-let [spos (get info (page (get item "url")))]
                         (merge spos item)
                         item))
                     items)
        present (into #{} (map #(page (get % "url"))) placed)
        first-member (reduce
                      (fn [acc item]
                        (let [sid (get item "stack-id")]
                          (if (and (string? sid) (not (contains? acc sid)))
                            (assoc acc sid item)
                            acc)))
                      {}
                      placed)
        extras (->> open-prs
                    (keep (fn [pr]
                            (let [u (get pr "url")
                                  s (get info u)]
                              (when (and (some? s) (not (contains? present u)))
                                (when-let [anchor (get first-member (get s "stack-id"))]
                                  (cond-> {"kind" (get anchor "kind")
                                           "topic" (get anchor "topic")}
                                    (contains? anchor "priority") (assoc "priority" (get anchor "priority"))
                                    (contains? anchor "deferred") (assoc "deferred" (get anchor "deferred"))
                                    true (assoc "url" u
                                                "stack-id" (get s "stack-id")
                                                "stack" (get s "stack"))))))))
                    (sort-by (fn [x] [(or (get x "stack-id") "") (or (get x "stack") 0)]))
                    vec)]
    (into placed extras)))

(defn- plain-url [url]
  (or (get (github-ref url) "url") url))

(defn group-items
  "Items the tab group holds: first chunk's, or every chunk's under `all-open`."
  [queue-plan mode]
  (let [chunks (get queue-plan "chunks" [])]
    (if (= mode "all-open")
      (into [] (mapcat #(get % "items")) chunks)
      (vec (or (get (first chunks) "items") [])))))

(defn group-urls
  "Ordered plain URLs for the tab group."
  [items]
  (mapv #(plain-url (get % "url")) items))

(defn needs-set
  "Whether a group holding `pages` (or nil if absent) must be updated to `target-urls`."
  [pages target-urls]
  (let [targets (vec (or target-urls []))
        same? (and (some? pages)
                   (= (vec pages) targets))]
    (and (not same?)
         (or (boolean (and (some? pages) (seq pages)))
             (boolean (seq targets))))))

(defn- label-of [item]
  (let [lbl (get item "label")]
    (if (and (string? lbl) (not= lbl ""))
      lbl
      (if-let [ref (github-ref (get item "url"))]
        (let [parts (str/split (subs (get ref "url") (count "https://github.com")) #"/" -1)]
          (str (get parts 1 "") "/" (get parts 2 "") "#" (get parts 4 "")))
        (get item "url")))))

(defn notification
  "The `Review ready` notification once the group holds `items`, or nil if empty."
  [items]
  (when-let [first-item (first items)]
    {"title" "Review ready"
     "message" (str (count items) " to review: " (label-of first-item))
     "url" (plain-url (get first-item "url"))
     "group" "review"}))

(defn announcement
  "The pre-load announcement for `title` and `target-urls`, or nil if empty."
  [title target-urls]
  (when (seq target-urls)
    (let [cnt (count target-urls)]
      {"title" "Review queue"
       "message" (str "Loading " cnt " review item" (if (> cnt 1) "s" "") " into the " title " tab group")
       "group" "review-start"})))

(defn delivered?
  "Whether `terminal-notifier -list <group>` output shows a row for `group`."
  [group output]
  (boolean
   (some (fn [line]
           (= group (first (str/split line #"\t" -1))))
         (rest (str/split-lines output)))))

(defn extract-named-group
  "Extracts the single matching named group from a protocol 2 `query` body."
  [data title]
  (let [raw-windows (if (and (map? data) (sequential? (get data "windows")))
                      (get data "windows")
                      [])
        groups (into []
                     (mapcat
                      (fn [win]
                        (if-not (and (map? win) (sequential? (get win "items")))
                          []
                          (keep
                           (fn [item]
                             (when (and (map? item)
                                        (= "group" (get item "kind"))
                                        (= title (get item "title"))
                                        (number? (get item "id")))
                               (let [raw-tabs (get item "tabs")
                                     tabs (if (sequential? raw-tabs)
                                            (into []
                                                  (keep (fn [t]
                                                          (when (and (map? t) (string? (get t "url")))
                                                            (get t "url"))))
                                                  raw-tabs)
                                            [])]
                                 {:id (get item "id") :tabs tabs})))
                           (get win "items")))))
                     raw-windows)]
    (cond
      (empty? groups)
      {"groupId" nil
       "pages" nil}

      (> (count groups) 1)
      {"failure" (str (count groups) " tab groups are titled " (json/write-json title))}

      :else
      {"groupId" (:id (first groups))
       "pages" (:tabs (first groups))})))

(defn interpret-tab-group-response
  "Interprets `{exit, stdout, stderr}` from `declarative-tab-groups query|apply --json`."
  [{:strs [exit stdout stderr]}]
  (let [parsed (json/parse-json (or stdout ""))
        answer (when (and (get parsed "ok") (map? (get parsed "value")))
                 (get parsed "value"))
        err-obj (when (and (some? answer) (map? (get answer "error")))
                  (get answer "error"))
        code (when (string? (get err-obj "code")) (get err-obj "code"))
        msg (when (string? (get err-obj "message")) (get err-obj "message"))
        said (if (some? code)
               (str code ": " (or msg ""))
               (str/trim (or stderr "")))
        mk-fail (fn [text]
                  (cond-> {"failure" text}
                    (some? code) (assoc "code" code)))]
    (cond
      (= exit 4)
      (mk-fail (str program-name " can't reach Google Chrome's extension ("
                    said "); start Google Chrome with the extension. " install-hint))

      (= exit 2)
      (mk-fail (str program-name " refused its arguments: " said))

      (nil? answer)
      (let [parts (filterv #(not= "" %) [(str/trim (or stdout "")) (str/trim (or stderr ""))])]
        (mk-fail (str program-name " exited " exit " without a JSON response: " (str/join " " parts))))

      (and (or (= exit 0) (= exit 3)) (true? (get answer "ok")))
      {"tab-group" (dissoc answer "protocol" "ok" "command")}

      :else
      (mk-fail (str program-name " failed: " said)))))

(defn report
  "Warnings to print on standard error and exit status (1 on failure, else 0)."
  [result]
  (let [skipped (let [sk (get-in result ["tab-group" "skipped"])]
                  (if (sequential? sk) sk []))
        form-warnings (into []
                            (keep (fn [entry]
                                    (when (and (map? entry)
                                               (= "unsubmitted-form" (get entry "reason")))
                                      (str "left open for its unsubmitted form: "
                                           (or (get entry "message") "")))))
                            skipped)
        warnings (cond-> []
                   (false? (get-in result ["announcement" "delivered"]))
                   (conj "the announcement notification wasn't delivered")

                   (false? (get-in result ["notification" "delivered"]))
                   (conj "the Review ready notification wasn't delivered")

                   true
                   (into form-warnings)

                   (contains? result "failure")
                   (conj (get result "failure")))]
    {"warnings" warnings
     "exit" (if (contains? result "failure") 1 0)}))
