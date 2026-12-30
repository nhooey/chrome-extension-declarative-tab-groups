(ns dtg.extension.queue
  "Single bounded FIFO queue guaranteeing strict read-your-writes across
  pipelined native-host requests and command-console replays.")

(def max-waiting 100)

(defn create-queue
  "Returns an `(fn enqueue [task-fn overflow-fn] -> Promise)` limiting queued
  waiting tasks to `limit` (default `max-waiting`)."
  ([] (create-queue max-waiting))
  ([limit]
   (let [tail (atom (js/Promise.resolve nil))
         unsettled (atom 0)]
     (fn [task-fn overflow-fn]
       (if (>= (dec @unsettled) limit)
         (js/Promise.resolve (overflow-fn))
         (do
           (swap! unsettled inc)
           (let [result (.then @tail (fn [_] (task-fn)))
                 settled (.then result (fn [_] nil) (fn [_] nil))]
             (reset! tail settled)
             (.then settled (fn [_] (swap! unsettled #(max 0 (dec %)))))
             result)))))))
