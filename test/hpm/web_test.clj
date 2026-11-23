(ns hpm.web-test
  (:require [clojure.test :refer [deftest is]]
            [hpm.web :as web]
            [hyper.context :as context]
            [hyper.subview :as subview]))

(deftest document-watch-survives-opening-and-closing-another-tab
  (let [app* (atom {})
        doc* (atom @web/document*)
        notified* (atom [])
        render! (fn [tab]
                  (let [req {:hyper/app-state app* :hyper/tab-id tab :hyper/session-id "test"}]
                    (with-bindings (context/render-bindings req app*)
                      (web/home req)
                      (context/flush-overlay! app*))
                    (subview/setup-new-watches! app* tab nil
                                                (fn [_] (swap! notified* conj tab)))))]
    (with-redefs [web/document* doc*]
      (try
        (render! "old")
        (render! "new")
        (is (= 2 (count (.getWatches doc*))))
        (swap! doc* update :version inc)
        (is (= #{"old" "new"} (set @notified*)))
        (doseq [sid (keys (get-in @app* [:tabs "new" :subviews]))]
          (subview/teardown-subview-watches! app* "new" sid))
        (reset! notified* [])
        (swap! doc* update :version inc)
        (is (= ["old"] @notified*))
        (finally
          (doseq [tab ["old" "new"]
                  sid (keys (get-in @app* [:tabs tab :subviews]))]
            (subview/teardown-subview-watches! app* tab sid)))))))
