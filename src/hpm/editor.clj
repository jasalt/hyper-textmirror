(ns hpm.editor
  (:require [hyper.core :as h]))

(h/defc pm-editor
  {:require [["/pm/editor.js" :as pm]]}
  [{:keys [feed]}]
  (render
   [:section
    [:div {:id "editor"}]
    [:p {:id "status" :role "status"} "Connecting…"]
    [:button {:id "draft" :hidden true :type "button"} "Download unsaved draft"]])
  (mount [root]
         (let [host (.-host (.getRootNode root))]
           (set! (.-editor ctx) (pm/mount root host (.-emit ctx) feed))))
  (update [_root]
          (.update (.-editor ctx) feed))
  (unmount [_root]
           (.dispose (.-editor ctx))))
