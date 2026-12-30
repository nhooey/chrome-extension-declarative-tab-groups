(ns dtg.host.claim
  "Atomic claim-socket coordination protocol ensuring at most one concurrent
  native-messaging host serves a socket path and never unlinks a live socket.")

(set! *warn-on-reflection* true)

(def ^:const claim-suffix-bytes 15)

(defn may-serve?
  "True iff none of the other claim probes answered."
  [other-probes]
  (not (some #(= :answered %) other-probes)))

(defn socket-step
  "Determines the pre-bind action for the target socket given its `path-kind`
  (`:absent`, `:socket`, `:other`) and optional `probe` (`:answered`, `:refused`, `:gone`)."
  [path-kind probe]
  (cond
    (= path-kind :absent) :bind
    (= path-kind :other) :not-a-socket
    (= probe :answered) :in-use
    (= probe :refused) :remove-then-bind
    :else :bind))

(defn claim-socket
  "Executes the atomic claim-and-bind protocol against `edge`. Every outcome
  other than `{:kind :bound}` closes and removes this host's own claim."
  [edge]
  (let [own ((:create-claim edge))
        others (filterv #(not= % own) ((:list-claims edge)))
        probes (mapv (fn [claim-name]
                       (let [p ((:probe-claim edge) claim-name)]
                         (when (= p :refused)
                           ((:remove-claim edge) claim-name))
                         p))
                     others)
        outcome (if-not (may-serve? probes)
                  {:kind :in-use}
                  (let [kind ((:inspect-socket edge))
                        probe (when (= kind :socket)
                                ((:probe-socket edge)))
                        step (socket-step kind probe)]
                    (case step
                      :in-use {:kind :in-use}
                      :not-a-socket {:kind :problem :message "it exists and is not a socket"}
                      :remove-then-bind (do
                                          ((:remove-socket edge))
                                          ((:bind-socket edge)))
                      :bind ((:bind-socket edge)))))]
    (when (not= (:kind outcome) :bound)
      ((:close-claim edge)))
    outcome))

(defn release-socket
  "Releases a bound socket in safe order: the main socket first (unlinking its
  path while guarded), then the claim socket."
  [edge]
  ((:close-socket edge))
  ((:close-claim edge)))
