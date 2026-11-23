(ns hpm.markdown.preview
  "Server-rendered presentation of accepted text, never editor state."
  (:require [nextjournal.markdown :as md]
            [clojure.string :as str]))

(defn safe-url? [url]
  (and (string? url)
       (not (re-find #"[\x00-\x20\x7f\\]" url))
       (not (str/starts-with? url "//"))
       (or (not (re-find #"^[^/?#]*:" url))
           (boolean (re-find #"(?i)^(https?|mailto):" url)))))

(def renderers
  (assoc md/default-hiccup-renderers
         :html-block (fn [_ node] [:pre (md/node->text node)])
         :html-inline (fn [_ node] (md/node->text node))
         :link (fn [ctx {:keys [attrs] :as node}]
                 (md/into-hiccup (if (safe-url? (:href attrs))
                                   [:a (select-keys attrs [:href :title])] [:span]) ctx node))
         :internal-link (fn [_ {:keys [text]}] text)
         :image (fn [_ {:keys [attrs] :as node}]
                  (if (and (safe-url? (:src attrs)) (not (str/starts-with? (:src attrs) "mailto:")))
                    [:img (assoc (select-keys attrs [:src :title]) :alt (md/node->text node) :loading "lazy")]
                    [:span (md/node->text node)]))
         :todo-item (fn [ctx {:keys [attrs] :as node}]
                      (md/into-hiccup [:li [:input {:type "checkbox" :disabled true :checked (:checked attrs)}]] ctx node))))

(defn render [text]
  (md/->hiccup renderers (md/parse {:disable-inline-formulas true} text)))
