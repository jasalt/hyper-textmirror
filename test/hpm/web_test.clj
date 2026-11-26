(ns hpm.web-test
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [hpm.collab.authority :as a]
            [hpm.web :as web]
            [hyper.context :as context]
            [hyper.subview :as subview]
            [hyper.test :as ht]))

(deftest landing-and-markdown-views
  (let [home (:body-html (ht/test-page web/home))
        markdown (:body-html (ht/test-page web/markdown-page))]
    (is (str/includes? home "href=\"/prosemirror\""))
    (is (str/includes? home "href=\"/markdown\""))
    (is (str/includes? home "href=\"/prosemirror-markdown\""))
    (is (not (str/includes? home "<pm-editor")))
    (is (str/includes? markdown "<markdown-editor"))
    (is (str/includes? markdown "endpoint=\"/collab/markdown/demo\""))
    (is (str/includes? markdown "<strong>together</strong>"))
    (is (str/includes? markdown "Accepted version 0"))))

(deftest shared-markdown-richtext-view
  (let [home (:body-html (ht/test-page web/home))
        page (:body-html (ht/test-page web/markdown-richtext-page))]
    (is (str/includes? home "href=\"/markdown-richtext\""))
    (is (str/includes? page "<markdown-richtext-editor"))
    (is (str/includes? page "endpoint=\"/collab/markdown-richtext/demo\""))
    (is (not (identical? web/markdown-document* web/markdown-richtext-document*)))
    (is (not (identical? web/prosemirror-markdown-document* web/markdown-richtext-document*)))))

(deftest editor-props-are-only-a-version-notification
  (let [doc* (atom @web/document*)]
    (with-redefs [web/document* doc*]
      (let [{:keys [body-html actions]} (ht/test-page web/prosemirror-page)]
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
                      (web/prosemirror-page req)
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
