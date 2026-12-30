(ns dtg.host.claim
  "Atomic claim-and-bind protocol ensuring at most one concurrent native-messaging
  host serves a given socket path, while safely replacing stale sockets."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}})

(def claim-suffix-bytes 15)

(defn may-serve?
  "Whether this host may serve, given what each other claim answered."
  [others]
  (not (boolean (some #{"answered"} others))))

(defn socket-step
  "What to do about the socket's path before binding it, given what is there."
  [kind probe]
  (cond
    (= kind "absent") "bind"
    (= kind "other") "not-a-socket"
    (= probe "answered") "in-use"
    (= probe "refused") "remove-then-bind"
    :else "bind"))

(defn ^:async claim-socket
  "Claims the socket and binds it, or finds another host serving it.
  Every outcome except `bound` releases this host's claim before returning."
  [edge]
  (let [own (js-await ((:create-claim edge)))
        listed (js-await ((:list-claims edge)))
        others (filterv #(not= % own) listed)
        probes (loop [idx 0
                      acc []]
                 (if (>= idx (count others))
                   acc
                   (let [cname (nth others idx)
                         p (js-await ((:probe-claim edge) cname))]
                     (when (= p "refused")
                       (js-await ((:remove-claim edge) cname)))
                     (recur (inc idx) (conj acc p)))))
        outcome (if-not (may-serve? probes)
                  {"kind" "in-use"}
                  (let [kind (js-await ((:inspect-socket edge)))
                        p (if (= kind "socket")
                            (js-await ((:probe-socket edge)))
                            nil)
                        step (socket-step kind p)]
                    (case step
                      "in-use" {"kind" "in-use"}
                      "not-a-socket" {"kind" "problem" "message" "it exists and is not a socket"}
                      "remove-then-bind" (do
                                           (js-await ((:remove-socket edge)))
                                           (js-await ((:bind-socket edge))))
                      "bind" (js-await ((:bind-socket edge))))))]
    (when (not= "bound" (get outcome "kind"))
      (js-await ((:close-claim edge))))
    outcome))

(defn ^:async release-socket
  "Releases a bound socket: the socket first, then the claim that guarded it."
  [edge]
  (js-await ((:close-socket edge)))
  (js-await ((:close-claim edge))))
