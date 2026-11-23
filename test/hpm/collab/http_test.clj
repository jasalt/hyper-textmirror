(ns hpm.collab.http-test
  (:require [clojure.test :refer [deftest is testing]]
            [cheshire.core :as json]
            [hpm.collab.authority :as a]
            [hpm.collab.authority-test :as at]
            [hpm.collab.http :as http]))

(defn- app [doc & [opts]]
  (http/wrap-collab (fn [_] {:status 299 :body "next"})
                    (merge {:document (fn [id] (when (= id "demo") doc))
                            :user (fn [_req] "server-user")}
                           opts)))

(defn- get* [handler uri & [params]]
  (handler {:request-method :get :uri uri :query-params (or params {})}))

(defn- post* [handler uri body & [headers]]
  (handler {:request-method :post :uri uri
            :headers (merge {"content-type" "application/json"} headers)
            :body (java.io.ByteArrayInputStream. (.getBytes ^String body "UTF-8"))}))

(defn- body [resp] (json/parse-string (:body resp) true))

(deftest head-is-cheap-epoch-and-version
  (let [doc (at/fresh)]
    (a/submit! doc (at/req doc))
    (is (= {:epoch (:epoch (a/snapshot doc)) :version 1} (a/head doc)))))

(deftest cursor-post-is-separate-and-uses-server-identity
  (let [d (at/fresh) store (hpm.collab.cursors/create-store d)
        h (app d {:cursors (constantly store)})
        payload (json/generate-string (merge (a/head d) {:instance "tab" :anchor 2 :head 4 :user "forged"}))]
    (try
      (is (= "accepted" (:status (body (post* h "/collab/demo/cursors" payload)))))
      (is (= "server-user" (get-in (hpm.collab.cursors/snapshot store) [:peers "tab" :user])))
      (is (= 0 (:version (a/head d))))
      (is (= 403 (:status (post* h "/collab/demo/cursors" payload {"origin" "https://evil" "host" "localhost"}))))
      (is (= 413 (:status (post* h "/collab/demo/cursors" (apply str (repeat 4097 "x"))))))
      (finally (hpm.collab.cursors/dispose! store)))))

(deftest unrelated-requests-pass-through
  (let [h (app (at/fresh))]
    (is (= 299 (:status (get* h "/"))))
    (is (= 299 (:status (get* h "/pm/editor.js"))))
    (is (= 299 (:status (get* h "/collabx/demo"))))))

(deftest snapshot-is-atomic-epoch-version-doc
  (let [doc (at/fresh) _ (a/submit! doc (at/req doc))
        r (get* (app doc) "/collab/demo")]
    (is (= 200 (:status r)))
    (is (= "application/json" (get-in r [:headers "Content-Type"])))
    (is (= "no-store" (get-in r [:headers "Cache-Control"])))
    (is (= (select-keys (a/snapshot doc) [:epoch :version :doc :schema-version])
           (select-keys (body r) [:epoch :version :doc :schema-version])))))

(deftest steps-since-a-version
  (let [doc (at/fresh) h (app doc)]
    (a/submit! doc (at/req doc {:instance "x" :steps [(at/insert-step 6 "a")]}))
    (a/submit! doc (at/req doc {:instance "y" :steps [(at/insert-step 7 "b")]}))
    (let [b (body (get* h "/collab/demo/steps" {"since" "1"}))]
      (is (= (:epoch (a/snapshot doc)) (:epoch b)))
      (is (= [1 2] [(:from b) (:to b)]))
      (is (= ["y"] (:client-ids b)))
      (is (= [(at/insert-step 7 "b")] (:steps b)))
      (is (nil? (:gap b))))
    (testing "future and truncated versions are gaps"
      (is (= "future" (:gap (body (get* h "/collab/demo/steps" {"since" "9"})))))
      (a/compact! doc 2)
      (is (= "truncated" (:gap (body (get* h "/collab/demo/steps" {"since" "0"}))))))
    (testing "since must be a non-negative integer"
      (doseq [p [{} {"since" "x"} {"since" "-1"} {"since" "1.5"}]]
        (is (= 400 (:status (get* h "/collab/demo/steps" p))) (pr-str p))))))

(deftest submit-returns-the-authority-outcome
  (let [doc (at/fresh) h (app doc)
        request (at/req doc {:user "forged"})
        r (post* h "/collab/demo/steps" (json/generate-string request))]
    (is (= 200 (:status r)))
    (is (= {:request-id (:request-id request) :status "accepted" :from 0 :to 1 :current 1} (body r)))
    (testing "a retried request gets the same outcome and is applied once"
      (is (= (body r) (body (post* h "/collab/demo/steps" (json/generate-string request)))))
      (is (= 1 (:version (a/snapshot doc)))))
    (testing "the user comes from the server, not the request body"
      (let [seen (atom nil)
            doc2 (a/new-document {:doc at/doc0 :authorize (fn [user _] (reset! seen user) true)})]
        (post* (app doc2) "/collab/demo/steps" (json/generate-string (at/req doc2 {:user "forged"})))
        (is (= "server-user" @seen))))))

(deftest cross-origin-posts-are-refused
  (let [doc (at/fresh) h (app doc)
        post (fn [headers] (post* h "/collab/demo/steps" (json/generate-string (at/req doc)) headers))]
    (is (= 403 (:status (post {"host" "app.example" "origin" "https://evil.example"}))))
    (is (= 0 (:version (a/snapshot doc))))
    (is (= 200 (:status (post {"host" "app.example:3010" "origin" "http://app.example:3010"}))))))

(deftest malformed-requests-are-refused
  (let [doc (at/fresh) h (app doc {:max-body 200})]
    (is (= 404 (:status (get* h "/collab/other"))))
    (is (= 404 (:status (get* h "/collab/other/steps" {"since" "0"}))))
    (is (= 405 (:status (h {:request-method :delete :uri "/collab/demo/steps"}))))
    (is (= 415 (:status (post* h "/collab/demo/steps" "{}" {"content-type" "text/plain"})))
        "JSON content type forces a CORS preflight for cross-origin posts")
    (is (= 400 (:status (post* h "/collab/demo/steps" "{nope"))))
    (is (= 400 (:status (post* h "/collab/demo/steps" "[1,2]"))))
    (is (= 413 (:status (post* h "/collab/demo/steps" (json/generate-string {:pad (apply str (repeat 300 "x"))})))))
    (is (= 0 (:version (a/snapshot doc))))))
