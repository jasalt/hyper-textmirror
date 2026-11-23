(ns hpm.markdown.changes
  "CodeMirror ChangeSet JSON: retained lengths or [deleted-length & inserted-lines].
  All positions and lengths are UTF-16 code units; newlines are LF."
  (:require [clojure.string :as str]))

(defn sections [changes]
  (when-not (and (vector? changes) (<= (count changes) 10000))
    (throw (ex-info "Expected bounded ChangeSet array" {})))
  (mapv (fn [part]
          (let [retain? (number? part)
                n (if retain? part (when (vector? part) (first part)))
                lines (when (vector? part) (rest part))]
            (when-not (and (integer? n) (<= 0 n 5000000)
                           (or retain? (and (seq part) (every? string? lines)
                                            (not-any? #(re-find #"[\r\n]" %) lines))))
              (throw (ex-info "Invalid ChangeSet section" {})))
            {:length n :insert (when-not retain? (str/join "\n" lines))}))
        changes))

(defn apply-changes [text changes]
  (let [parts (sections changes)
        length (count text)]
    (when-not (= length (reduce + 0 (map :length parts)))
      (throw (ex-info "ChangeSet length does not match document" {})))
    (loop [pos 0 parts (seq parts) out (StringBuilder.)]
      (if-let [{:keys [length insert]} (first parts)]
        (recur (+ pos length) (next parts)
               (.append out ^String (if (some? insert) insert (subs text pos (+ pos length)))))
        (str out)))))

(defn map-pos
  "Equivalent to ChangeSet.mapPos in Simple mode. Association defaults to +1."
  ([changes pos] (map-pos changes pos 1))
  ([changes pos assoc]
   (loop [parts (seq (sections changes)) a 0 b 0]
     (if-let [{:keys [length insert]} (first parts)]
       (let [end (+ a length) inserted (when (some? insert) (count insert))]
         (cond
           (and (nil? insert) (> end pos)) (+ b (- pos a))
           (and (some? insert) (or (> end pos) (and (= end pos) (neg? assoc) (zero? length))))
           (if (or (= pos a) (neg? assoc)) b (+ b inserted))
           :else (recur (next parts) end (+ b (or inserted length)))))
       (if (> pos a) (throw (ex-info "Position outside ChangeSet" {})) b)))))
