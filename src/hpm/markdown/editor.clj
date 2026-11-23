(ns hpm.markdown.editor
  (:require [hyper.core :as h]))

(h/defc markdown-editor
  {:require [["/pm/markdown.js" :as cm]]}
  [{:keys [endpoint head cursors]}]
  (render [:section [:div {:id "editor"}]
           [:p {:id "status" :role "status"} "Connecting…"]
           [:button {:id "draft" :hidden true :type "button"} "Download unsaved draft"]])
  (mount [root]
         (let [host (.-host (.getRootNode root))]
           (set! (.-editor ctx) (cm/mount root host endpoint head cursors))))
  (update [_root] (.update (.-editor ctx) head cursors))
  (unmount [_root] (.dispose (.-editor ctx))))
