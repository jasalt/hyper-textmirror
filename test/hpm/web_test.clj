(ns hpm.web-test
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [hpm.collab.authority :as a]
            [hpm.web :as web]
            [hyper.context :as context]
            [hyper.subview :as subview]
            [hyper.test :as ht]))

(deftest editor-props-are-only-a-version-notification
  (let [doc* (atom @web/document*)]
    (with-redefs [web/document* doc*]
      (let [{:keys [body-html actions]} (ht/test-page web/home)]
        (is (str/includes? body-html "endpoint=\"/collab/demo\""))
        (let [[_ attrs] (re-find #"<pm-editor([^>]*)>" body-html)
              head (some-> (re-find #"head=\"([^\"]*)\"" attrs) second
                           (str/replace "&quot;" "\"") (json/parse-string true))]
          (is (= (a/head doc*) head) "only epoch and version are rendered")
          (is (= #{"id" "endpoint" "head" "cursors"} (set (map second (re-seq #"\s([a-z-]+)=" attrs))))
              "only head and ephemeral cursors, no document or steps"))
        (is (= 1 (count actions)) "only the unrelated-render button registers an action")))))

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
