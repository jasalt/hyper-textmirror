(ns hpm.uploads-test
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [hpm.uploads :as uploads]))

(deftest uploads-and-downloads
  (let [dir (.toFile (java.nio.file.Files/createTempDirectory "uploads-test" (make-array java.nio.file.attribute.FileAttribute 0)))
        handler (uploads/wrap-uploads (constantly {:status 418}) dir)
        post (fn [bytes headers]
               (handler {:uri "/uploads" :request-method :post :headers headers
                         :body (java.io.ByteArrayInputStream. bytes)}))]
    (try
      (is (= 418 (:status (handler {:uri "/" :request-method :get}))))
      (is (= 403 (:status (post (.getBytes "hello") {}))))
      (is (= 400 (:status (post (byte-array 0) {"x-file-upload" "1"}))))
      (is (= 413 (:status (post (byte-array (inc uploads/max-bytes)) {"x-file-upload" "1"}))))
      (doseq [[bytes image?] [[(.getBytes "<svg onload='alert(1)'/>") false]
                              [(byte-array (map unchecked-byte [137 80 78 71 13 10 26 10])) true]]]
        (let [result (post bytes {"x-file-upload" "1"})
              {:keys [url image]} (json/parse-string (:body result) true)
              download (handler {:uri url :request-method :get})]
          (is (= 201 (:status result)))
          (is (= image? image))
          (is (= 200 (:status download)))
          (is (= (seq bytes) (seq (java.nio.file.Files/readAllBytes (.toPath (:body download))))))
          (is (= "nosniff" (get-in download [:headers "X-Content-Type-Options"])))
          (is (= (if image? "image/png" "application/octet-stream")
                 (get-in download [:headers "Content-Type"])))
          (is (nil? (:body (handler {:uri url :request-method :head}))))))
      (is (= 404 (:status (handler {:uri "/uploads/../../deps.edn" :request-method :get}))))
      (finally
        (doseq [file (reverse (file-seq dir))] (io/delete-file file))))))
