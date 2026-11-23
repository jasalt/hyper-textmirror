(ns hpm.web
  "Minimal Hyper application; restart with (start!) after changing handler options."
  (:require [clojure.java.io :as io]
            [hyper.core :as h]
            [hpm.editor :refer [pm-editor]]
            [hpm.collab.authority :as authority]
            [hpm.collab.delivery :as delivery]))

(defonce server* (atom nil))
(defonce code-version* (atom 0))
(defonce hyper-state* (atom {}))

(defonce document*
  (authority/new-document
   {:doc {:type "doc" :content [{:type "paragraph" :content [{:type "text" :text "Edit together. "}]}]}}))

(defn home [_]
  (let [tab* (h/tab-cursor [:pm "demo"] {})
        counter* (h/tab-cursor :counter 0)]
    [:main
     [:h1 "Collaborative ProseMirror"]
     [:p "Open this page in another tab. Edits are validated by native Clojure and delivered over Hyper SSE."]
     [:button {:data-on:click (h/action (swap! counter* inc))} "Unrelated render"]
     [:span {:id "counter"} " Count: " @counter*]
     ;; Let Hyper generate a tab-scoped region ID. In v0.3.0 a shared
     ;; explicit ID also shares the document watch key across tabs.
     (h/reactive [document* tab*]
                 [:section
                  (pm-editor
                   {:id "demo-editor"
                    :feed (delivery/feed document* @tab*)
                    :data-on:pm-hello (h/action
                                       (reset! tab* (delivery/hello @tab* document* (:instance $detail))))
                    :data-on:pm-resync (h/action
                                        (reset! tab* (delivery/resync @tab* document* (:instance $detail))))
                    :data-on:pm-submit (h/action
                                        (let [[tab _out] (delivery/submit @tab* document* (assoc $detail :user "anonymous"))]
                                          (reset! tab* tab)))
                    :data-on:pm-ack (h/action
                                     (reset! tab* (delivery/ack @tab* document* $detail)))})])]))

(def routes [["/" {:name :home :title "hyper-prosemirror" :get #'home}]])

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
    :head #'page-head))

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
