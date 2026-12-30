(ns dtg.console.reagami-hiccup
  "Pure-data Hiccup bridge over `reagami/render`: normalizes Cherry persistent
  Hiccup vectors, maps, keywords, lazy child sequences, `:on` action tables,
  and `:reagami/on-{mount,update,unmount}` lifecycle hooks into Reagami's
  JS-array/object vnode input."
  (:require ["reagami" :as reagami]
            [clojure.string :as str]))

(declare hiccup->reagami)

(defn- key-name [k]
  (if (keyword? k)
    (name k)
    (str k)))

(defn- style->js [style-map]
  (let [out (js-obj)]
    (doseq [[k v] style-map
            :when (some? v)]
      (aset out (key-name k) (if (keyword? v) (name v) (str v))))
    out))

(defn- attach-events! [out events-map dispatch-fn]
  (doseq [[ev-key actions] events-map
          :when (seq actions)]
    (let [prop (str "on-" (key-name ev-key))]
      (aset out prop
            (fn [dom-ev]
              (when (some? dispatch-fn)
                (dispatch-fn {:dom-event dom-ev} actions)))))))

(defn- attach-lifecycle! [out on-mount on-update on-unmount dispatch-fn]
  (when (or (seq on-mount) (seq on-update) (seq on-unmount))
    (aset out "on-render"
          (fn [^js ctx]
            (when (some? dispatch-fn)
              (let [lifecycle (aget ctx "lifecycle")
                    hook-data {:node (aget ctx "node")
                               :memory (aget ctx "state")
                               :remember (aget ctx "save")}]
                (case lifecycle
                  "mount" (when (seq on-mount) (dispatch-fn hook-data on-mount))
                  "update" (when (seq on-update) (dispatch-fn hook-data on-update))
                  "unmount" (when (seq on-unmount) (dispatch-fn hook-data on-unmount))
                  nil)))))))

(defn- attrs->js [attrs-map dispatch-fn]
  (let [out (js-obj)
        on-mount (:reagami/on-mount attrs-map)
        on-update (:reagami/on-update attrs-map)
        on-unmount (:reagami/on-unmount attrs-map)]
    (doseq [[k v] attrs-map
            :when (and (some? v)
                       (not (contains? #{:on
                                         :reagami/on-mount
                                         :reagami/on-update
                                         :reagami/on-unmount}
                                       k)))]
      (let [k-str (key-name k)
            v-out (cond
                    (and (= "class" k-str) (sequential? v))
                    (str/join " " (remove str/blank? (keep identity v)))

                    (and (= "style" k-str) (map? v))
                    (style->js v)

                    (keyword? v)
                    (name v)

                    :else v)]
        (aset out k-str v-out)))
    (when-let [events-map (:on attrs-map)]
      (attach-events! out events-map dispatch-fn))
    (attach-lifecycle! out on-mount on-update on-unmount dispatch-fn)
    out))

(defn- append-child! [out child dispatch-fn]
  (cond
    (or (nil? child) (false? child))
    (.push out nil)

    (and (not (vector? child))
         (not (string? child))
         (sequential? child))
    (doseq [item child]
      (append-child! out item dispatch-fn))

    :else
    (.push out (hiccup->reagami child dispatch-fn))))

(defn hiccup->reagami
  "Converts an immutable Cherry Hiccup tree into Reagami's JS vnode input."
  ([node]
   (hiccup->reagami node nil))
  ([node dispatch-fn]
   (cond
     (or (nil? node) (false? node))
     nil

     (or (string? node) (number? node) (true? node))
     node

     (keyword? node)
     (name node)

     (vector? node)
     (let [cnt (count node)
           raw-tag (nth node 0)
           tag (if (keyword? raw-tag) (name raw-tag) raw-tag)
           has-attrs? (and (> cnt 1) (map? (nth node 1)))
           start-idx (if has-attrs? 2 1)
           out #js [tag]]
       (when has-attrs?
         (.push out (attrs->js (nth node 1) dispatch-fn)))
       (loop [idx start-idx]
         (when (< idx cnt)
           (append-child! out (nth node idx) dispatch-fn)
           (recur (inc idx))))
       out)

     (sequential? node)
     (let [out #js []]
       (doseq [item node]
         (append-child! out item dispatch-fn))
       out)

     :else
     node)))

(defn render!
  "Renders an immutable Cherry Hiccup tree into `root` using `reagami/render`."
  ([root hiccup]
   (render! root hiccup nil))
  ([root hiccup dispatch-fn]
   (reagami/render root (hiccup->reagami hiccup dispatch-fn))))
