(ns hpm.prosemirror-markdown-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [hpm.collab.authority :as authority]
            [hpm.prosemirror-markdown :as pm-markdown]
            [hpm.web :as web]
            [hyper.test :as ht]))

(deftest markdown-page-and-accepted-preview
  (let [{:keys [body-html]} (ht/test-page web/prosemirror-markdown-page)]
    (is (str/includes? body-html "endpoint=\"/collab/prosemirror-markdown/demo\""))
    (is (str/includes? body-html "<pm-markdown-editor"))
    (is (str/includes? body-html "<pre class=\"markdown-source\"># Collaborative Markdown"))
    (is (str/includes? body-html "Edit **together** in another tab as rich text."))
    (is (str/includes? body-html "Accepted version 0"))))

(deftest serializes-markdown-schema-nodes
  (let [doc {:type "doc"
             :content [{:type "heading" :attrs {:level 2}
                        :content [{:type "text" :text "Title"}]}
                       {:type "paragraph"
                        :content [{:type "text" :text "read "}
                                  {:type "text" :marks [{:type "strong"}] :text "this"}
                                  {:type "text" :text " and "}
                                  {:type "text" :marks [{:type "link" :attrs {:href "https://example.org"}}]
                                   :text "more"}]}
                       {:type "blockquote"
                        :content [{:type "paragraph" :content [{:type "text" :text "quote"}]}]}
                       {:type "bullet_list" :attrs {:tight true}
                        :content [{:type "list_item"
                                   :content [{:type "paragraph" :content [{:type "text" :text "one"}]}]}]}
                       {:type "code_block" :attrs {:params "clj"}
                        :content [{:type "text" :text "(+ 1 2)"}]}]}]
    (is (= (str "## Title\n\n"
                "read **this** and [more](https://example.org)\n\n"
                "> quote\n\n"
                "* one\n\n"
                "```clj\n(+ 1 2)\n```")
           (pm-markdown/to-markdown doc)))))

(deftest serialization-escapes-literal-markdown
  (is (= "1\\. literal\n\n\\# heading\n\n\\* not a list"
         (pm-markdown/to-markdown
          {:type "doc" :content [{:type "paragraph" :content [{:type "text" :text "1. literal"}]}
                                  {:type "paragraph" :content [{:type "text" :text "# heading"}]}
                                  {:type "paragraph" :content [{:type "text" :text "* not a list"}]}]}))))

(deftest authority-accepts-the-markdown-schema
  (let [d (authority/new-document
           {:schema pm-markdown/schema
            :doc {:type "doc"
                  :content [{:type "heading" :attrs {:level 1}
                             :content [{:type "text" :text "Hi"}]}]}})
        out (authority/submit! d {:request-id (str (random-uuid)) :instance "i" :user "u"
                                  :epoch (:epoch (authority/snapshot d)) :version 0
                                  :steps [{:stepType "replace" :from 3 :to 3
                                           :slice {:content [{:type "text" :text "!"}]}}]})]
    (is (= "accepted" (:status out)))
    (is (= "Hi!" (get-in (authority/snapshot d) [:doc :content 0 :content 0 :text])))))
