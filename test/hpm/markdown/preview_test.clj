(ns hpm.markdown.preview-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [hpm.markdown.preview :as preview]))

(deftest rendering-and-url-policy
  (is (= [:div [:h1 {:id "hello"} "Hello"] [:p [:strong "world"]]] (preview/render "# Hello\n\n**world**")))
  (doseq [url ["javascript:alert(1)" "data:text/html,x" "//evil.example" "java\nscript:x" "https:\\evil.example"]]
    (is (not (preview/safe-url? url))))
  (doseq [url ["https://example.org" "/local" "#heading" "mailto:a@example.org"]]
    (is (preview/safe-url? url)))
  (let [rendered (preview/render "[bad](javascript:alert)\n\n<script>alert(1)</script>")]
    (is (not (str/includes? (pr-str rendered) ":href")))
    (is (str/includes? (pr-str rendered) "<script>"))
    (is (not-any? #(and (vector? %) (= :script (first %))) (tree-seq coll? seq rendered)))))
