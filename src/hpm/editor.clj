(ns hpm.editor
  (:require [hyper.core :as h]))

;; `head` is only a change notification ({epoch version}); the editor pulls and
;; pushes steps itself at `endpoint` (see hpm.collab.http).
(h/defc pm-editor
  {:require [["/pm/editor.js" :as pm]]}
  [{:keys [endpoint head]}]
  (render
   [:section
    [:div {:id "editor"}]
    [:p {:id "status" :role "status"} "Connecting…"]
    [:button {:id "draft" :hidden true :type "button"} "Download unsaved draft"]])
  (mount [root]
         (let [host (.-host (.getRootNode root))]
           (set! (.-editor ctx) (pm/mount root host endpoint head))))
  (update [_root]
          (.update (.-editor ctx) head))
  (unmount [_root]
           (.dispose (.-editor ctx))))
