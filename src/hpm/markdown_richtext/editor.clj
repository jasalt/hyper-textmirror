(ns hpm.markdown-richtext.editor
  (:require [hyper.core :as h]))

(h/defc markdown-richtext-editor
  {:require [["/pm/markdown-richtext.js" :as editors]]}
  [{:keys [endpoint head cursors]}]
  (render
   [:section
    [:div {:style "display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:1rem"}
     [:section [:h2 "Markdown"] [:div {:id "editor"}]]
     [:section [:h2 "Rich text"] [:div {:id "richtext"}]]]
    [:p {:id "status" :role "status"} "Connecting…"]
    [:button {:id "draft" :hidden true :type "button"} "Download unsaved draft"]])
  (mount [root]
         (let [host (.-host (.getRootNode root))]
           (set! (.-editor ctx) (editors/mount root host endpoint head cursors))))
  (update [_root] (.update (.-editor ctx) head cursors))
  (unmount [_root] (.dispose (.-editor ctx))))
