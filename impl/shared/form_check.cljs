(ns form-check
  "Standalone unsubmitted-form check compiled via `squint-cljs --elide-imports`
  with zero runtime imports so Chrome can serialize `hasUnsubmittedForm` via
  `Function.prototype.toString()` and execute it in isolated page frames.")

(defn ^boolean hasUnsubmittedForm [raw-page]
  (let [page (if (identical? raw-page js/undefined) js/globalThis raw-page)
        matches (fn ^boolean [element selectors]
                  (try
                    ^boolean (js/Boolean (.matches element selectors))
                    (catch :default _
                      false)))
        reset-value (fn [control]
                      (let [local-name (.-localName control)
                            probe (.createElement (.-document page) local-name)]
                        (when (identical? local-name "input")
                          (set! (.-type probe) (.-type control))
                          (set! (.-multiple probe) (.-multiple control)))
                        (set! (.-value probe) (.-defaultValue control))
                        (.-value probe)))
        text-differs (fn ^boolean [control]
                       (and (not ^boolean (js/Boolean (.-readOnly control)))
                            (or (not (identical? (.-value control) (reset-value control)))
                                (and (not (identical? (.-value control) ""))
                                     ^boolean (matches control ":user-valid, :user-invalid")))))
        input-differs (fn ^boolean [input]
                        (let [t (.-type input)]
                          (if (or (identical? t "hidden")
                                  (identical? t "button")
                                  (identical? t "submit")
                                  (identical? t "reset")
                                  (identical? t "image")
                                  (identical? t "range")
                                  (identical? t "color"))
                            false
                            (if (or (identical? t "checkbox")
                                    (identical? t "radio"))
                              (not (identical? (.-checked input) (.-defaultChecked input)))
                              (if (identical? t "file")
                                (let [files (.-files input)]
                                  (and (not (identical? files nil))
                                       (not (identical? files js/undefined))
                                       (> (.-length files) 0)))
                                ^boolean (text-differs input))))))
        select-differs (fn ^boolean [select]
                         (let [options (js/Array.from (.-options select))]
                           (if ^boolean (js/Boolean (.-multiple select))
                             ^boolean (.some options
                                             (fn ^boolean [option]
                                               (not (identical? (.-selected option)
                                                                (.-defaultSelected option)))))
                             (let [marked (.lastIndexOf
                                           (.map options (fn [option] (.-defaultSelected option)))
                                           true)
                                   expected (if (not (identical? marked -1))
                                              marked
                                              (if (> (.-size select) 1)
                                                -1
                                                (.findIndex options
                                                            (fn ^boolean [option]
                                                              (not ^boolean (matches option ":disabled"))))))]
                               (not (identical? (.-selectedIndex select) expected))))))
        differs (fn ^boolean [control]
                  (let [ln (.-localName control)]
                    (if (identical? ln "input")
                      ^boolean (input-differs control)
                      (if (identical? ln "textarea")
                        ^boolean (text-differs control)
                        (if (identical? ln "select")
                          ^boolean (select-differs control)
                          false)))))
        editable (fn ^boolean [control]
                   (and (not ^boolean (matches control ":disabled"))
                        (or (and (identical? (.-localName control) "input")
                                 (identical? (.-type control) "file"))
                            ^boolean (js/Boolean (.checkVisibility control)))))
        collect-controls (fn [start-root]
                           (let [queue #js [start-root]
                                 acc #js []]
                             (loop [idx 0]
                               (when (< idx (.-length queue))
                                 (let [root (aget queue idx)
                                       direct (js/Array.from (.querySelectorAll root "input, textarea, select"))
                                       all-els (js/Array.from (.querySelectorAll root "*"))]
                                   (.forEach direct (fn [c] (.push acc c)))
                                   (.forEach all-els
                                             (fn [el]
                                               (let [sr (.-shadowRoot el)]
                                                 (when (and (not (identical? sr nil))
                                                            (not (identical? sr js/undefined)))
                                                   (.push queue sr)))))
                                   (recur (+ idx 1)))))
                             acc))
        controls (collect-controls (.-document page))]
    (if ^boolean (.some controls
                        (fn ^boolean [control]
                          (and ^boolean (differs control)
                               ^boolean (editable control))))
      true
      (let [nav (.-navigator page)
            ua (if (and (not (identical? nav nil))
                        (not (identical? nav js/undefined)))
                 (.-userActivation nav)
                 nil)]
        (if (not (and (not (identical? ua nil))
                      (not (identical? ua js/undefined))
                      (identical? (.-hasBeenActive ua) true)))
          false
          (let [event (.createEvent (.-document page) "BeforeUnloadEvent")
                _ (.initEvent event "beforeunload" false true)
                _ (.dispatchEvent page event)
                rv (.-returnValue event)
                rv-tag (.call (.-toString (.-prototype js/Object)) rv)]
            (or (identical? (.-defaultPrevented event) true)
                (and (identical? rv-tag "[object String]")
                     (not (identical? rv ""))))))))))

(defn tabFormState [frames]
  (let [arr (js/Array.from frames)]
    (if ^boolean (.some arr
                        (fn ^boolean [frame]
                          (and (not (identical? frame nil))
                               (not (identical? frame js/undefined))
                               (identical? (.-result frame) true))))
      "unsubmitted"
      (if (> (.-length arr) 0)
        (if ^boolean (.every arr
                             (fn ^boolean [frame]
                               (and (not (identical? frame nil))
                                    (not (identical? frame js/undefined))
                                    (identical? (.-result frame) false))))
          "clean"
          "unchecked")
        "unchecked"))))
