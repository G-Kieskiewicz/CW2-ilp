# Auto Marker Test
Change your terminal to be `Git Bash` in terminal settings.<br>
```shell
cd source
```
## 1. Build the application and the image
```shell
mvn clean package
docker build -t ilp:cw2 .
```
## 2. Export the image exactly as it goes into the submission zip
```shell
docker save ilp:cw2 -o ilp_submission_image.tar
```
## 3. Simulate the marker's clean Docker daemon: remove the local tag, then load the image back from the tar alone
```shell
docker rmi ilp:cw2
docker load -i ilp_submission_image.tar
```
## 4. Stand up the external environment (LocalStack + bucket/table init + tariff service in marking mode), as the marker pre-provisions its own
```shell
TARIFF_SERVICE_MODE=marking docker compose up -d localstack aws-init tariff-service
docker compose wait aws-init # returns once the bucket and table exist
```
## 5. Start your container on the Compose network with a dynamic host port, exactly like the marker (the network name is resolved, not typed)
```shell
NET=$(docker inspect -f \
'{{ range $k, $v := .NetworkSettings.Networks }}{{ $k }}{{ end }}' \
"$(docker compose ps -q localstack)")
docker run -d --name ilp-marker-test --network "$NET" \
-e SERVER_PORT=8080 \
-e SPRING_PROFILES_ACTIVE=marker \
-e TARIFF_SERVICE_URL=http://tariff-service:8082 \
-e AWS_ENDPOINT=http://localstack:4566 \
-e AWS_REGION=eu-central-1 \
-e AWS_ACCESS_KEY_ID=test \
-e AWS_SECRET_ACCESS_KEY=test \
-e MANIFEST_ARCHIVE_BUCKET=campusshop-dispatch-manifests \
-e SHIPMENT_TABLE=campusshop-shipments \
-p 0:8080 ilp:cw2
```
## 6. Resolve the host port Docker assigned and build the base URL
```shell
HOST_PORT=$(docker port ilp-marker-test 8080 | head -n 1 | cut -d: -f2)
BASE="http://localhost:$HOST_PORT"
echo "service under test: $BASE"
```
## 7. Wait until the service reports UP (the marker polls the same way)
```shell
until curl -s "$BASE/actuator/health" | grep -q '"status":"UP"'; do
sleep 1
done
echo "service is UP"
```
## Positive Requests (must succeed):
- [x] P1
```shell
curl -i "$BASE/actuator/health"
```
Result
```
  HTTP/1.1 200
  Content-Type: application/vnd.spring-boot.actuator.v3+json
  Transfer-Encoding: chunked
  Date: Fri, 27 Nov 2026 11:46:01 GMT

  {"status":"UP"}`1
```
- [x] P2
```shell
curl -i -X POST "$BASE/dispatch/manifests" \
-H "Content-Type: application/json" \
-d '{
"manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
"carrier": { "carrierId": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b", "name": "Campus Couriers", "contactEmail":
"ops@campus-couriers.example" },
"dispatchDate": "2026-11-20",
"originWarehouse": "EDI-01",
"parcels": [ { "tariffCode": "TRF-1", "weightKg": 2.5 }, { "tariffCode": "TRF-2", "weightKg": 0.8 } ],
"carrierInternalNotes": "must be preserved in the archived manifest"
}'
CARRIER=9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b   # constant in this plan, no need to parse it

echo "BASE=[$BASE]"
echo "CARRIER=[$CARRIER}"

curl -i "$BASE/carriers/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/shipments"
```

Set `REF` using `REF=...(shipmentRef)...`

```shell
REF=949057d3-ec8c-44f8-af80-ce3fe8542441
```

Result
```
HTTP/1.1 201
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 12:35:07 GMT

{"shipmentRef":"8318ac9f-a37c-4eaf-9f67-24404ef9a8d8",
"manifestNo":"4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
"carrierId":"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"dispatchDate":"2026-11-20",
"registeredAt":"2026-11-27T12:35:07.568668197Z",
"state":"REGISTERED","parcelCount":2,
"totalCharge":16.9900,
"manifestKey":"manifests/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/8318ac9f-a37c-4eaf-9f67-24404ef9a8d8.json",
"parcels":[{"parcelNo":1,"tariffCode":"TRF-1","serviceName":"Standard","weightKg":2.5,"baseFee":4.5,"pricePerKg":1.2,"fuelSurchargeRate":0.1,"charge":8.250,"rating":"RATED"},{"parcelNo":2,"tariffCode":"TRF-2","serviceName":"Express","weightKg":0.8,"baseFee":6.0,"pricePerKg":2.0,"fuelSurchargeRate":0.15,"charge":8.7400,"rating":"RATED"}]}

```
- [x] P3
```shell
$AWS s3 cp "s3://campusshop-dispatch-manifests/\
manifests/$CARRIER/$REF.json" -
$AWS dynamodb get-item \
--table-name campusshop-shipments \
--key '{"shipmentRef":{"S":"'"$REF"'"}}'
```
Commands weren't recognised so I used claude to fix-em:
```shell
$MSYS_NO_PATHCONV=1 docker compose exec -T localstack awslocal s3 cp "s3://campusshop-dispatch-manifests/manifests/$CARRIER/$REF.json" -

docker compose exec -T localstack awslocal dynamodb get-item --region eu-central-1 --table-name campusshop-shipments --key "{\"shipmentRef\":{\"S\":\"$REF\"}}"
```
Result
```
{
"manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
"carrier": { "carrierId": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b", "name": "Campus Couriers", "contactEmail":
"ops@campus-couriers.example" },
"dispatchDate": "2026-11-20",
"originWarehouse": "EDI-01",
"parcels": [ { "tariffCode": "TRF-1", "weightKg": 2.5 }, { "tariffCode": "TRF-2", "weightKg": 0.8 } ],
"carrierInternalNotes": "must be preserved in the archived manifest"
}{
    "Item": {
        "parcelCount": {
            "N": "2"
        },
        "totalCharge": {
            "N": "16.99"
        },
        "shipmentRef": {
            "S": "8318ac9f-a37c-4eaf-9f67-24404ef9a8d8"
        },
        "manifestNo": {
            "S": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8"
        },
        "dispatchDate": {
            "S": "2026-11-20"
        },
        "manifestKey": {
            "S": "manifests/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/8318ac9f-a37c-4eaf-9f67-24404ef9a8d8.json"
        },
        "registeredAt": {
            "S": "2026-11-27T12:35:07.568668197Z"
        },
        "state": {
            "S": "REGISTERED"
        },
        "carrierId": {
            "S": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b"
        }
    }
}

```
- [x] P4
```shell
curl -i "$BASE/shipments/$REF"
```
Result
```
HTTP/1.1 200
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 12:42:13 GMT

{"shipmentRef":"8318ac9f-a37c-4eaf-9f67-24404ef9a8d8","
manifestNo":"4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
"carrierId":"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"dispatchDate":"2026-11-20",
"registeredAt":"2026-11-27T12:35:07.568668197Z",
"state":"REGISTERED",
"parcelCount":2,
"totalCharge":16.99,
"manifestKey":"manifests/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/8318ac9f-a37c-4eaf-9f67-24404ef9a8d8.json"}


```
- [x] P5
```shell
curl -i "$BASE/shipments/$REF/manifest"
```
Result
```
HTTP/1.1 200
Content-Type: application/json
Content-Length: 430
Date: Fri, 27 Nov 2026 12:44:05 GMT

{
"manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
"carrier": { 
  "carrierId": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b", 
  "name": "Campus Couriers", 
  "contactEmail":
"ops@campus-couriers.example" },
"dispatchDate": "2026-11-20",
"originWarehouse": "EDI-01",
"parcels": [ 
{ "tariffCode": "TRF-1", "weightKg": 2.5 }, 
{ "tariffCode": "TRF-2", "weightKg": 0.8 } ],
"carrierInternalNotes": "must be preserved in the archived manifest"
}


```
- [x] P6
```shell
curl -i "$BASE/carriers/$CARRIER/shipments"
```
Result
```
HTTP/1.1 200
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 12:46:33 GMT

[{
"shipmentRef":"8318ac9f-a37c-4eaf-9f67-24404ef9a8d8",
"manifestNo":"4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
"carrierId":"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"dispatchDate":"2026-11-20",
"registeredAt":"2026-11-27T12:35:07.568668197Z",
"state":"REGISTERED",
"parcelCount":2,
"totalCharge":16.99,
"manifestKey":"manifests/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/8318ac9f-a37c-4eaf-9f67-24404ef9a8d8.json"
}]


```
- [x] P7
```shell
curl -i -X POST "$BASE/dispatch/manifests" \
-H "Content-Type: application/json" \
-d '{
"manifestNo":
"6d5c4b3a-2f1e-4d0c-9b8a-7f6e5d4c3b2a",
"carrier": {
"carrierId":
"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"name": "Campus Couriers",
"contactEmail":
"ops@campus-couriers.example" },
"dispatchDate": "2026-11-20",
"parcels": [
{ "tariffCode": "TRF-1", "weightKg": 2.5 },
{ "tariffCode": "TRF-350", "weightKg": 1.0 }
] }'
```
Result
```
HTTP/1.1 201 
Content-Type: application/json
Transfer-Encoding: chunked
Date: Sat, 28 Nov 2026 12:46:23 GMT

{"shipmentRef":"086949ed-5d6b-4654-afbe-fb2e8e549981",
"manifestNo":"6d5c4b3a-2f1e-4d0c-9b8a-7f6e5d4c3b2a",
"carrierId":"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"dispatchDate":"2026-11-20",
"registeredAt":"2026-11-28T12:46:23.051340088Z",
"state":"REGISTERED",
"parcelCount":2,
"totalCharge":8.25,
"manifestKey":"manifests/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/086949ed-5d6b-4654-afbe-fb2e8e549981.json",
"parcels":[
{"parcelNo":1,
"tariffCode":"TRF-1",
"serviceName":"Standard",
"weightKg":2.5,
"baseFee":4.5,
"pricePerKg":1.2,
"fuelSurchargeRate":0.1,
"charge":8.25,
"rating":"RATED"},
{"parcelNo":2,
"tariffCode":"TRF-350",
"serviceName":null,
"weightKg":1.0,
"baseFee":null,
"pricePerKg":null,
"fuelSurchargeRate":null,
"charge":null,
"rating":"UNRATED"}]}
```
- [x] P8
```shell
curl -i -X DELETE "$BASE/shipments/$REF"
```
Result
```
HTTP/1.1 204
Date: Fri, 27 Nov 2026 13:30:25 GMT
```
- [x] P9
```shell
curl -i "$BASE/shipments/$REF"
```
Results
```
HTTP/1.1 404
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:31:07 GMT

{"errorCode":"SHIPMENT_NOT_FOUND",
"detail":"No shipment exists for shipmentRef 82b18009-cc96-45df-a662-e3c159b1fbff",
"occurredAt":"2026-11-27T13:31:07.667594853Z",
"path":"/shipments/82b18009-cc96-45df-a662-e3c159b1fbff"}
```

## Negative requests (must fail cleanly,  no S3 object and no DynamoDB item)
- [x] N1
```shell
curl -i -X POST "$BASE/dispatch/manifests" \
-H "Content-Type: application/json" \
-d '{ "manifestNo": "x", "parcels":
[ { "tariffCode": "TRF-1", "weightKg": 1, '
```
Results
```shell
HTTP/1.1 400
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:32:26 GMT
Connection: close

{"errorCode":"MALFORMED_MANIFEST",
"detail":"Manifest is not valid JSON",
"occurredAt":"2026-11-27T13:32:26.207120665Z",
"path":"/dispatch/manifests"}
```
- [x] N2
```shell
curl -i -X POST "$BASE/dispatch/manifests" \
-H "Content-Type: application/json" -d '{
"manifestNo":
"4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e702",
"carrier": { "name": "Campus Couriers",
"contactEmail":
"ops@campus-couriers.example" },
"dispatchDate": "2026-11-20",
"parcels": [ { "tariffCode": "TRF-1",
"weightKg": 1 } ] }'
```
Results
```shell
HTTP/1.1 400
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:33:00 GMT
Connection: close

{"errorCode":"VALIDATION_FAILED",
"detail":"Manifest validation failed",
"occurredAt":"2026-11-27T13:33:00.211317024Z",
"path":"/dispatch/manifests",
"violations":["carrier.carrierId: must not be blank"]}
```
-[x] N3
```shell
curl -i -X POST "$BASE/dispatch/manifests" \
-H "Content-Type: application/json" -d '{
"manifestNo":
"4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e703",
"carrier": {
"carrierId":
"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"name": "Campus Couriers",
"contactEmail": "not-an-email" },
"dispatchDate": "2026-11-20",
"parcels": [ { "tariffCode": "TRF-1",
"weightKg": 1 } ] }'
```
Results
```shell
HTTP/1.1 400
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:36:55 GMT
Connection: close

{"errorCode":"VALIDATION_FAILED",
"detail":"Manifest validation failed",
"occurredAt":"2026-11-27T13:36:55.587564921Z",
"path":"/dispatch/manifests",
"violations":[
"carrier.contactEmail: must be a well-formed email address"
]}
```
- [x] N4
```shell
curl -i -X POST "$BASE/dispatch/manifests" \
-H "Content-Type: application/json" -d '{
"manifestNo":
"4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e704",
"carrier": {
"carrierId":
"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"name": "Campus Couriers",
"contactEmail":
"ops@campus-couriers.example" },
"dispatchDate": "2026-11-20",
"parcels": [] }'
```
Results
```shell
HTTP/1.1 400
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:39:19 GMT
Connection: close

{"errorCode":"VALIDATION_FAILED",
"detail":"Manifest validation failed",
"occurredAt":"2026-11-27T13:39:19.286377212Z",
"path":"/dispatch/manifests",
"violations":["parcels: must not be empty"]}
```
- [x] N5
```shell
curl -i -X POST "$BASE/dispatch/manifests" \
-H "Content-Type: application/json" -d '{
"manifestNo":
"4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e705",
"carrier": {
"carrierId":
"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"name": "Campus Couriers",
"contactEmail":
"ops@campus-couriers.example" },
"dispatchDate": "2026-11-20",
"parcels": [ { "tariffCode": "TRF-1",
"weightKg": 0 } ] }'
```
Results
```shell
HTTP/1.1 400
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:44:39 GMT
Connection: close

{"errorCode":"VALIDATION_FAILED",
"detail":"Manifest validation failed",
"occurredAt":"2026-11-27T13:44:39.027626758Z",
"path":"/dispatch/manifests",
"violations":["parcels[0].weightKg: must be greater than 0"]}
```
- [x] N6
```shell
curl -i "$BASE/shipments/\
00000000-0000-4000-8000-000000000000"
```
Results
```shell
HTTP/1.1 404
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:45:34 GMT

{"errorCode":"SHIPMENT_NOT_FOUND",
"detail":"No shipment exists for shipmentRef 00000000-0000-4000-8000-000000000000",
"occurredAt":"2026-11-27T13:45:34.107070128Z",
"path":"/shipments/00000000-0000-4000-8000-000000000000"}
```
- [x] N7
```shell
curl -i "$BASE/shipments/\
00000000-0000-4000-8000-000000000000/manifest"
```
Results
```shell
HTTP/1.1 404
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:46:46 GMT

{"errorCode":"SHIPMENT_NOT_FOUND",
"detail":"No shipment exists for shipmentRef 00000000-0000-4000-8000-000000000000",
"occurredAt":"2026-11-27T13:46:46.904698489Z",
"path":"/shipments/00000000-0000-4000-8000-000000000000/manifest"}

```
- [x] N8
```shell
curl -i -X DELETE "$BASE/shipments/\
00000000-0000-4000-8000-000000000000"
```
Results
```shell
HTTP/1.1 404
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:47:38 GMT

{"errorCode":"SHIPMENT_NOT_FOUND",
"detail":"No shipment exists for shipmentRef 00000000-0000-4000-8000-000000000000",
"occurredAt":"2026-11-27T13:47:38.424542150Z",
"path":"/shipments/00000000-0000-4000-8000-000000000000"}

```
- [x] N9
```shell
curl -i -X POST "$BASE/dispatch/manifests" \
-H "Content-Type: application/json" -d '{
"manifestNo":
"6d5c4b3a-2f1e-4d0c-9b8a-7f6e5d4c3b2a",
"carrier": {
"carrierId":
"9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
"name": "Campus Couriers",
"contactEmail":
"ops@campus-couriers.example" },
"dispatchDate": "2026-11-20",
"parcels": [ { "tariffCode": "TRF-1",
"weightKg": 2.5 } ] }'
```
Results
```shell
HTTP/1.1 409
Content-Type: application/json
Transfer-Encoding: chunked
Date: Fri, 27 Nov 2026 13:48:33 GMT

{"errorCode":"DUPLICATE_MANIFEST",
"detail":"Manifest 6d5c4b3a-2f1e-4d0c-9b8a-7f6e5d4c3b2a has already been registered",
"occurredAt":"2026-11-27T13:48:33.501615311Z",
"path":"/dispatch/manifests"}
```

## 8. Tear down (the marker discards your container and the environment too)
```shell
docker rm -f ilp-marker-test
docker compose down
```