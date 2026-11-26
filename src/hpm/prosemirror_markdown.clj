(ns hpm.prosemirror-markdown
  "CommonMark-compatible ProseMirror schema and accepted-document Markdown source."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [pm.model.schema :as model]))

(def spec
  (json/parse-string (slurp (io/resource "prosemirror-markdown-schema.json")) true))

(def schema (model/schema spec))

;; ---- Markdown serialization ------------------------------------------------
;; A small Clojure counterpart to prosemirror-markdown's default serializer for
;; this schema. Preview text is derived only from accepted nodes.

(defn- escape-text [text]
  (-> text
      (str/replace #"[`*\\\[\]_~]" #(str "\\" %))
      (str/replace #"(?m)^(\+ |[-*>])" #(str "\\" %))
      (str/replace #"(?m)^(\s*)(#{1,6})(?=\s|$)"
                   (fn [[_ indent hashes]] (str indent "\\" hashes)))
      (str/replace #"(?m)^(\s*\d+)\.(?=\s)" (fn [[_ number]] (str number "\\.")))))

(defn- split-edge-whitespace [text]
  (let [leading (or (re-find #"^\s*" text) "")
        trailing (or (re-find #"\s*$" text) "")
        start (count leading)
        end (- (count text) (count trailing))]
    (if (> end start)
      [leading (subs text start end) trailing]
      [text "" ""])))

(defn- code-span [text]
  (let [runs (map count (re-seq #"`+" text))
        ticks (apply str (repeat (if (seq runs) (inc (apply max runs)) 1) "`"))
        padded? (or (seq runs) (str/starts-with? text " ") (str/ends-with? text " "))
        pad (if padded? " " "")]
    (str ticks pad text pad ticks)))

(defn- escape-url [url]
  (str/replace (or url "") #"[()\\\"]" #(str "\\" %)))

(defn- title-suffix [title]
  (when-not (str/blank? title)
    (str " \"" (str/replace title "\"" #(str "\\" %)) "\"")))

(defn- mark-bounds [{:keys [type attrs]}]
  (case type
    "em" ["*" "*"]
    "strong" ["**" "**"]
    "link" ["[" (str "](" (escape-url (:href attrs)) (title-suffix (:title attrs)) ")")]
    nil))

(defn- render-text [{:keys [text marks]}]
  (let [text (or text "")
        marks (or marks [])
        code? (some #(= "code" (:type %)) marks)
        expel? (some #(#{"em" "strong"} (:type %)) marks)
        [leading core trailing] (if expel? (split-edge-whitespace text) ["" text ""])
        base (cond
               (empty? core) ""
               code? (code-span core)
               :else (escape-text core))
        marked (reduce (fn [content mark]
                         (if-let [[open close] (mark-bounds mark)]
                           (str open content close)
                           content))
                       base
                       (remove #(= "code" (:type %)) marks))]
    (str leading marked trailing)))

(defn- render-inline [content]
  (apply str
         (map (fn [{:keys [type attrs] :as node}]
                (case type
                  "text" (render-text node)
                  "hard_break" "\\\n"
                  "image" (str "![" (escape-text (or (:alt attrs) "")) "]("
                               (escape-url (:src attrs))
                               (title-suffix (:title attrs)) ")")
                  ""))
              content)))

(defn- list-lines [first-prefix continuation-prefix text]
  (let [lines (str/split text #"\n" -1)]
    (str/join "\n"
              (cons (str first-prefix (first lines))
                    (map #(if (str/blank? %) "" (str continuation-prefix %))
                         (rest lines))))))

(declare render-block)

(defn- render-item [item]
  (str/join "\n\n" (remove str/blank? (map render-block (:content item)))))

(defn- render-list [items tight? marker]
  (str/join (if tight? "\n" "\n\n")
            (map-indexed (fn [index item]
                           (let [[first-prefix continuation] (marker index)]
                             (list-lines first-prefix (apply str (repeat continuation " "))
                                         (render-item item))))
                         items)))

(defn- code-fence [text]
  (let [runs (keep #(when (>= (count %) 3) (count %)) (re-seq #"`+" text))]
    (apply str (repeat (if (seq runs) (inc (apply max runs)) 3) "`"))))

(defn- render-block [{:keys [type attrs content]}]
  (let [content (or content [])]
    (case type
      "doc" (str/join "\n\n" (remove str/blank? (map render-block content)))
      "paragraph" (render-inline content)
      "heading" (str (apply str (repeat (max 1 (min 6 (:level attrs))) "#")) " "
                     (render-inline content))
      "blockquote" (let [body (str/join "\n\n" (remove str/blank? (map render-block content)))]
                     (str/join "\n" (map #(if (str/blank? %) ">" (str "> " %))
                                         (str/split body #"\n" -1))))
      "horizontal_rule" "---"
      "code_block" (let [text (apply str (map #(or (:text %) "") content))
                         fence (code-fence text)]
                     (str fence (or (:params attrs) "") "\n" text "\n" fence))
      "bullet_list" (render-list content (:tight attrs)
                                 (constantly ["* " 2]))
      "ordered_list" (let [start (or (:order attrs) 1)
                           width (count (str (+ start (dec (count content)))))
                           indent (+ width 2)]
                       (render-list content (:tight attrs)
                                    (fn [index]
                                      (let [number (str (+ start index))]
                                        [(str (apply str (repeat (- width (count number)) " "))
                                              number ". ")
                                         indent]))))
      "list_item" (render-item {:content content})
      (str/join "\n\n" (remove str/blank? (map render-block content))))))

(defn to-markdown [doc]
  (render-block doc))
