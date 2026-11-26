(ns hpm.web
  "Minimal Hyper application; restart with (start!) after changing handler options."
  (:require [clojure.java.io :as io]
            [hyper.core :as h]
            [hpm.editor :refer [pm-editor]]
            [hpm.uploads :as uploads]
            [hpm.collab.authority :as authority]
            [hpm.collab.http :as collab-http]
            [hpm.collab.cursors :as cursors]
            [hpm.markdown.authority :as markdown]
            [hpm.markdown.editor :refer [markdown-editor]]
            [hpm.markdown-richtext.editor :refer [markdown-richtext-editor]]
            [hpm.markdown.preview :as preview]
            [hpm.prosemirror-markdown :as pm-markdown]
            [hpm.prosemirror-markdown.editor :refer [pm-markdown-editor]]))

(defonce server* (atom nil))
(defonce code-version* (atom 0))
(defonce hyper-state* (atom {}))

(defonce document*
  (authority/new-document
   {:doc {:type "doc" :content [{:type "paragraph" :content [{:type "text" :text "Edit together. "}]}]}}))

(defonce cursor-store (cursors/create-store document*))

(defonce markdown-document*
  (markdown/new-document {:text "# Collaborative Markdown\n\nEdit **together** in another tab.\n\n- CodeMirror owns typing and selections.\n- Hyper renders this preview from accepted text.\n"}))

(defonce markdown-cursor-store
  (cursors/create-store markdown-document* {:advance-cursor markdown/advance-cursor}))

(defonce markdown-richtext-document*
  (markdown/new-document {:text "# One document, two editors\n\nEdit **either pane**. Each keeps its own cursor.\n"}))

(defonce markdown-richtext-cursor-store
  (cursors/create-store markdown-richtext-document* {:advance-cursor markdown/advance-cursor}))

(defonce markdown-preview*
  (atom (let [{:keys [epoch version text]} (markdown/snapshot markdown-document*)]
          {:epoch epoch :version version :hiccup (delay (preview/render text))})))

(defn publish-markdown-preview! [_ _ old new]
  (when (not= (select-keys old [:epoch :version]) (select-keys new [:epoch :version]))
    (reset! markdown-preview* {:epoch (:epoch new) :version (:version new)
                               :hiccup (delay (preview/render (:text new)))})))

(add-watch markdown-document* ::preview publish-markdown-preview!)

(defonce prosemirror-markdown-document*
  (authority/new-document
   {:schema pm-markdown/schema
    :doc {:type "doc"
          :content [{:type "heading" :attrs {:level 1}
                     :content [{:type "text" :text "Collaborative Markdown"}]}
                    {:type "paragraph"
                     :content [{:type "text" :text "Edit "}
                               {:type "text" :marks [{:type "strong"}] :text "together"}
                               {:type "text" :text " in another tab as rich text."}]}
                    {:type "bullet_list" :attrs {:tight true}
                     :content [{:type "list_item"
                                :content [{:type "paragraph" :content [{:type "text" :text "ProseMirror owns typing and selections."}]}]}
                               {:type "list_item"
                                :content [{:type "paragraph" :content [{:type "text" :text "Hyper renders this preview from accepted nodes."}]}]}]}]}}))

(defonce prosemirror-markdown-cursor-store
  (cursors/create-store prosemirror-markdown-document*))

(defonce prosemirror-markdown-preview*
  (atom (let [{:keys [epoch version doc]} (authority/snapshot prosemirror-markdown-document*)]
          {:epoch epoch :version version :markdown (delay (pm-markdown/to-markdown doc))})))

(defn publish-prosemirror-markdown-preview! [_ _ old new]
  (when (not= (select-keys old [:epoch :version]) (select-keys new [:epoch :version]))
    (reset! prosemirror-markdown-preview*
            {:epoch (:epoch new) :version (:version new)
             :markdown (delay (pm-markdown/to-markdown @(:doc new)))})))

(add-watch prosemirror-markdown-document* ::preview publish-prosemirror-markdown-preview!)

(defonce cursor-sweeper
  (let [executor (java.util.concurrent.Executors/newSingleThreadScheduledExecutor
                  (reify java.util.concurrent.ThreadFactory
                    (newThread [_ runnable] (doto (Thread. runnable "cursor-expiry") (.setDaemon true)))))]
    (.scheduleAtFixedRate executor ^Runnable #(doseq [store [cursor-store markdown-cursor-store
                                                             prosemirror-markdown-cursor-store
                                                             markdown-richtext-cursor-store]]
                                                (cursors/expire! store))
                          5 5 java.util.concurrent.TimeUnit/SECONDS)
    executor))

(defn home [_]
  [:main [:h1 "Collaborative editors"]
   [:p "Four independent demos; one Hyper application and shared synchronization transport."]
   [:ul
    [:li [:a {:href "/prosemirror"} "ProseMirror — rich text"]]
    [:li [:a {:href "/prosemirror-markdown"} "ProseMirror — Markdown-compatible rich text"]]
    [:li [:a {:href "/markdown"} "CodeMirror — Markdown source and server preview"]]
    [:li [:a {:href "/markdown-richtext"} "Markdown + rich text — edit the same document"]]]])

(defn prosemirror-page [_]
  (let [counter* (h/tab-cursor :counter 0)]
    [:main
     [:a {:href "/"} "← Editors"]
     [:h1 "Collaborative ProseMirror"]
     [:p "Open this page in another tab. Edits are validated by native Clojure; Hyper announces new versions and editors pull steps over HTTP."]
     [:button {:data-on:click (h/action (swap! counter* inc))} "Unrelated render"]
     [:span {:id "counter"} " Count: " @counter*]
     ;; Let Hyper generate a tab-scoped region ID. In v0.3.0 a shared
     ;; explicit ID also shares the document watch key across tabs.
     ;; Only {epoch version} is rendered: coalesced renders lose nothing.
     (h/reactive [document* (:state cursor-store)]
                 [:section
                  (pm-editor {:id "demo-editor"
                              :endpoint "/collab/demo"
                              :head (authority/head document*)
                              :cursors (cursors/snapshot cursor-store)})])]))

(defn prosemirror-markdown-page [_]
  [:main.markdown-page.prosemirror-markdown-page
   [:a {:href "/"} "← Editors"]
   [:h1 "Collaborative ProseMirror Markdown"]
   [:p "Open this page in another tab to edit rich text in a Markdown-compatible schema. Preview shows the accepted Markdown source."]
   [:div.markdown-workspace
    (h/reactive [prosemirror-markdown-document* (:state prosemirror-markdown-cursor-store)]
                [:section [:h2 "Source"]
                 (pm-markdown-editor {:id "prosemirror-markdown-demo"
                                      :endpoint "/collab/prosemirror-markdown/demo"
                                      :head (authority/head prosemirror-markdown-document*)
                                      :cursors (cursors/snapshot prosemirror-markdown-cursor-store)})])
    (h/reactive [prosemirror-markdown-preview*]
                (let [{:keys [epoch version markdown]} @prosemirror-markdown-preview*]
                  [:section.markdown-preview {:data-epoch epoch :data-version version}
                   [:h2 "Raw Markdown"] [:p.preview-version (str "Accepted version " version)]
                   [:pre.markdown-source @markdown]]))]])

(defn markdown-page [_]
  [:main.markdown-page
   [:a {:href "/"} "← Editors"]
   [:h1 "Collaborative Markdown"]
   [:p "Open this page in another tab to edit together and see remote selections. Preview shows accepted server text."]
   [:div.markdown-workspace
    (h/reactive [markdown-document* (:state markdown-cursor-store)]
                [:section [:h2 "Source"]
                 (markdown-editor {:id "markdown-demo" :endpoint "/collab/markdown/demo"
                                   :head (markdown/head markdown-document*)
                                   :cursors (cursors/snapshot markdown-cursor-store)})])
    (h/reactive [markdown-preview*]
                (let [{:keys [epoch version hiccup]} @markdown-preview*]
                  [:section.markdown-preview {:data-epoch epoch :data-version version}
                   [:h2 "Preview"] [:p.preview-version (str "Accepted version " version)]
                   @hiccup]))]])

(defn markdown-richtext-page [_]
  [:main.markdown-page
   [:a {:href "/"} "← Editors"]
   [:h1 "Markdown + rich text"]
   [:p "Both panes edit one Markdown document with independent cursors. Rich-text edits normalize Markdown syntax. Use CommonMark content; unsupported Markdown extensions may be lost on rich-text edits."]
   (h/reactive [markdown-richtext-document* (:state markdown-richtext-cursor-store)]
               (markdown-richtext-editor {:id "markdown-richtext-demo"
                                          :endpoint "/collab/markdown-richtext/demo"
                                          :head (markdown/head markdown-richtext-document*)
                                          :cursors (cursors/snapshot markdown-richtext-cursor-store)}))])

(def routes
  [["/" {:name :home :title "Collaborative editors" :get #'home}]
   ["/prosemirror" {:name :prosemirror :title "ProseMirror" :get #'prosemirror-page}]
   ["/markdown" {:name :markdown :title "Markdown" :get #'markdown-page}]
   ["/markdown-richtext" {:name :markdown-richtext :title "Markdown + rich text" :get #'markdown-richtext-page}]
   ["/prosemirror-markdown" {:name :prosemirror-markdown :title "ProseMirror Markdown"
                              :get #'prosemirror-markdown-page}]])

(defn page-head [_]
  (let [css (slurp (io/resource "public/app.css"))
        digest (.digest (java.security.MessageDigest/getInstance "SHA-256")
                        (.getBytes css java.nio.charset.StandardCharsets/UTF_8))
        version (.formatHex (java.util.HexFormat/of) digest)]
    [[:link {:rel "stylesheet" :href "/pm/hyper-prosemirror-client.css"}]
     [:link {:rel "stylesheet" :href (str "/app.css?v=" version)}]]))

(defn watch-code!
  "Re-evaluating view functions refreshes connected clients."
  []
  (doseq [v (vals (ns-interns 'hpm.web)) :when (fn? @v)]
    (add-watch v ::reload (fn [& _] (swap! code-version* inc)))))

(defn make-handler []
  (h/create-handler #'routes
                    :static-resources "public"
                    :app-state hyper-state*
                    :watches [code-version*]
                    :source-map? (= "true" (System/getenv "SOURCE_MAPS"))
                    :head #'page-head
                    :middleware [uploads/wrap-uploads
                                 #(collab-http/wrap-collab % {:document (fn [id] (when (= id "demo") document*))
                                                              :user (constantly "Anonymous")
                                                              :cursors (fn [id] (when (= id "demo") cursor-store))})
                                 #(collab-http/wrap-collab % {:prefix "/collab/markdown"
                                                              :document (fn [id] (when (= id "demo") markdown-document*))
                                                              :user (constantly "Anonymous")
                                                              :snapshot markdown/snapshot :head markdown/head
                                                              :changes markdown/updates-since :submit markdown/submit!
                                                              :changes-path "updates"
                                                              :cursors (fn [id] (when (= id "demo") markdown-cursor-store))})
                                 #(collab-http/wrap-collab % {:prefix "/collab/markdown-richtext"
                                                              :document (fn [id] (when (= id "demo") markdown-richtext-document*))
                                                              :user (constantly "Anonymous")
                                                              :snapshot markdown/snapshot :head markdown/head
                                                              :changes markdown/updates-since :submit markdown/submit!
                                                              :changes-path "updates"
                                                              :cursors (fn [id] (when (= id "demo") markdown-richtext-cursor-store))})
                                 #(collab-http/wrap-collab % {:prefix "/collab/prosemirror-markdown"
                                                              :document (fn [id] (when (= id "demo") prosemirror-markdown-document*))
                                                              :user (constantly "Anonymous")
                                                              :cursors (fn [id] (when (= id "demo") prosemirror-markdown-cursor-store))})]))

(defn stop! []
  (when-let [server @server*]
    (h/stop! server)
    (reset! server* nil)))

(defn start!
  ([] (start! {}))
  ([{:keys [port] :or {port 3010}}]
   (stop!)
   (watch-code!)
   (reset! server* (h/start! (make-handler) {:port port}))
   (println (str "hyper-prosemirror: http://localhost:" port))
   @server*))

(defn -main [& _]
  (start! {:port (Integer/parseInt (or (System/getenv "PORT") "3010"))}))
