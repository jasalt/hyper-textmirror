(ns hpm.markdown.authority-test
  (:require [clojure.test :refer [deftest is]]
            [hpm.markdown.authority :as a]
            [hpm.markdown.changes :as c]
            [hpm.collab.cursors :as cursors]
            [hpm.collab.http :as http]
            [cheshire.core :as json]))

(defn request [doc changes]
  (merge (a/head doc) {:request-id (str (random-uuid)) :instance "one"
                       :updates [{:clientID "one" :changes changes}]}))

(deftest text-changes-and-cursor-coordinates
  (is (= "a😀\nxz" (c/apply-changes "a😀z" [3 [0 "" "x"] 1])))
  (is (= "az" (c/apply-changes "a😀z" [1 [2] 1])))
  (is (= 4 (c/map-pos [1 [0 "abc"] 2] 1 1)))
  (is (= 1 (c/map-pos [1 [0 "abc"] 2] 1 -1)))
  (is (= 2 (c/map-pos [1 [2 "x"] 1] 2 1)))
  (doseq [changes [[-1] [[0 "a\nb"]] ["x"] [3] [[1.5]]]]
    (is (thrown? Exception (c/apply-changes "abc😀" changes)))))

(deftest differential-changeset-fixtures
  (doseq [{:keys [text changes result positions]} (json/parse-string (slurp "test/hpm/markdown/changes-fixtures.json") true)]
    (is (= result (c/apply-changes text changes)))
    (doseq [[position before after] positions]
      (is (= before (c/map-pos changes position -1)))
      (is (= after (c/map-pos changes position 1))))))

(deftest authoritative-batches-retries-and-gaps
  (let [d (a/new-document {:text "abc"}) r (request d [1 [0 "X"] 2]) out (a/submit! d r)]
    (is (= "accepted" (:status out)))
    (is (= "aXbc" (:text (a/snapshot d))))
    (is (= out (a/submit! d r)))
    (is (= "conflict" (:status (a/submit! d (assoc r :updates [])))))
    (is (= "stale" (:status (a/submit! d (assoc r :request-id "stale")))))
    (is (= "wrong-epoch" (:status (a/submit! d (assoc r :request-id "epoch" :epoch "old")))))
    (let [r (request d [4])
          r (update r :updates conj {:clientID "one" :changes [[5]]})]
      (is (= "invalid" (:status (a/submit! d r))))
      (is (= 1 (:version @d)))
      (is (= "aXbc" (:text @d))))
    (is (= 1 (count (:updates (a/updates-since d 0)))))
    (a/compact! d 1)
    (is (= :truncated (:gap (a/updates-since d 0))))
    (is (= :future (:gap (a/updates-since d 2))))))

(deftest text-cursors-follow-accepted-changes-and-expire
  (let [d (a/new-document {:text "abc"}) now (atom 100)
        store (cursors/create-store d {:advance-cursor a/advance-cursor :clock #(deref now) :ttl 30})]
    (try
      (is (= "accepted" (:status (cursors/update! store "Alice" (merge (a/head d) {:instance "peer" :anchor 1 :head 2})))))
      (a/submit! d (request d [[0 "X"] 3]))
      (is (= [2 3 1] ((juxt :anchor :head :version) (get-in (cursors/snapshot store) [:peers "peer"]))))
      (is (= "accepted" (:status (cursors/update! store "Bob" {:epoch (:epoch @d) :version 0 :instance "late" :anchor 1 :head 1}))))
      (is (= 2 (get-in (cursors/snapshot store) [:peers "late" :head])))
      (is (= "invalid" (:status (cursors/update! store "Bob" (merge (a/head d) {:instance "bad" :anchor 999 :head 999})))))
      (reset! now 131)
      (cursors/expire! store)
      (is (empty? (:peers (cursors/snapshot store))))
      (finally (cursors/dispose! store)))))

(deftest independent-http-authority
  (let [d (a/new-document {:text "abc"})
        h (http/wrap-collab (constantly {:status 299})
                            {:prefix "/collab/markdown" :document #(when (= % "demo") d)
                             :snapshot a/snapshot :head a/head :changes a/updates-since
                             :submit a/submit! :changes-path "updates"})
        body #(json/parse-string (:body %) true)
        r (request d [3 [0 "!"]])
        response (h {:request-method :post :uri "/collab/markdown/demo/updates"
                     :headers {"content-type" "application/json"}
                     :body (java.io.ByteArrayInputStream. (.getBytes (json/generate-string r) "UTF-8"))})
        updates (body (h {:request-method :get :uri "/collab/markdown/demo/updates"
                          :query-params {"since" "0"}}))]
    (is (= "abc!" (:text (body (h {:request-method :get :uri "/collab/markdown/demo"})))))
    (is (= 299 (:status (h {:request-method :get :uri "/collab/demo"}))))
    (is (= "accepted" (:status (body response))))
    (is (= 1 (count (:updates updates))))))
